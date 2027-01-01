package cc.wecraft.octant.internal.craft;

import cc.wecraft.octant.api.OctantApi;
import cc.wecraft.octant.api.ConfigService;
import cc.wecraft.octant.api.craft.CraftException;
import cc.wecraft.octant.api.craft.CraftJournal;
import cc.wecraft.octant.api.craft.CraftQuote;
import cc.wecraft.octant.api.craft.CraftService;
import cc.wecraft.octant.api.craft.CraftSession;
import cc.wecraft.octant.api.craft.CraftSessionFinishedEvent;
import cc.wecraft.octant.api.craft.CraftSessionStartedEvent;
import cc.wecraft.octant.api.craft.CraftSessionState;
import cc.wecraft.octant.api.craft.QualityRoll;
import cc.wecraft.octant.api.craft.Recipe;
import cc.wecraft.octant.api.craft.RecipeLoadReport;
import cc.wecraft.octant.api.craft.UnlockService;
import cc.wecraft.octant.api.item.ItemService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 主线程炼制事务服务：一次性报价、同工位串行、读条、品质与回滚。
 *
 * <p>会话和报价只存在内存。默认 journal 在 begin 前保存背包快照；自定义 journal
 * 可把仓库、经济等副作用纳入同一边界。服务关闭或玩家退出时优先取消 RUNNING
 * 会话，避免读条结束后才尝试向离线玩家返还材料。</p>
 */
public final class SimpleCraftService implements CraftService {

    private final OctantApi api;
    private final ItemService items;
    private final Logger logger;
    private final long maximumDurationTicks;
    private final int historyMaximum;
    private final long quoteTtlMillis;
    private final SimpleRecipeBook recipeBook;
    private final CraftRecipeLoader recipeLoader;
    private final Map<UUID, IssuedQuote> issuedQuotes = new LinkedHashMap<>();
    private final Map<UUID, SimpleCraftSession> sessions = new LinkedHashMap<>();
    private final Map<UUID, CraftJournal> sessionJournals = new LinkedHashMap<>();
    private final Map<StationKey, SimpleCraftSession> active = new LinkedHashMap<>();
    private final CraftJournalStore journalStore;
    private boolean closed;

    public SimpleCraftService(OctantApi api, ItemService items, ConfigService configs, Logger logger,
                              long maximumDurationTicks, int historyMaximum,
                              long quoteTtlTicks, Path recipesDirectory, Path journalDirectory) {
        this.api = Objects.requireNonNull(api, "api");
        this.items = Objects.requireNonNull(items, "items");
        this.logger = Objects.requireNonNull(logger, "logger");
        if (maximumDurationTicks < 1 || historyMaximum < 1 || quoteTtlTicks < 1) {
            throw new IllegalArgumentException("craft duration/history/quote TTL must be positive");
        }
        this.maximumDurationTicks = maximumDurationTicks;
        this.historyMaximum = historyMaximum;
        this.quoteTtlMillis = quoteTtlTicks * 50L;
        this.recipeBook = new SimpleRecipeBook(this::unlocks);
        this.recipeLoader = new CraftRecipeLoader(configs, logger, recipesDirectory);
        this.journalStore = journalDirectory == null
                ? null : new CraftJournalStore(journalDirectory, logger);
    }

    @Override
    public SimpleRecipeBook recipes() {
        return recipeBook;
    }

    @Override
    public synchronized RecipeLoadReport reloadRecipes() {
        requireMainThread();
        requireOpen();
        RecipeLoadReport report = recipeLoader.reload(recipeBook);
        if (!report.clean()) {
            logger.warning("Craft recipes loaded with problems: " + report.summary());
            report.problems().forEach(problem -> logger.warning("craft recipe: " + problem));
        }
        return report;
    }

    /** 配方目录，供命令诊断显示。 */
    public Path recipeDirectory() {
        return recipeLoader.directory();
    }

    @Override
    public synchronized CraftQuote quote(UUID playerId, String recipeId) {
        requireMainThread();
        requireOpen();
        Objects.requireNonNull(playerId, "playerId");
        purgeExpiredQuotes();
        Recipe recipe = recipeBook.find(recipeId).orElseThrow(() ->
                new CraftException(CraftException.Reason.RECIPE_NOT_FOUND,
                        "recipe not found: " + recipeId));
        if (recipe.durationTicks() > maximumDurationTicks) {
            throw new CraftException(CraftException.Reason.RECIPE_TOO_LONG,
                    "recipe duration " + recipe.durationTicks() + " exceeds maximum "
                            + maximumDurationTicks);
        }
        UnlockService unlock = unlocks();
        if (!unlock.unlocked(playerId, recipe)) {
            throw new CraftException(CraftException.Reason.RECIPE_LOCKED,
                    unlock.reason(playerId, recipe));
        }
        CraftQuote quote = new CraftQuote(UUID.randomUUID(), playerId, recipe);
        issuedQuotes.put(quote.id(), new IssuedQuote(quote, System.currentTimeMillis()));
        return quote;
    }

    @Override
    public CraftSession start(CraftQuote quote) {
        return start(quote, new SimpleCraftJournal(
                Objects.requireNonNull(quote, "quote"), items));
    }

    @Override
    public synchronized CraftSession start(CraftQuote quote, CraftJournal journal) {
        requireMainThread();
        requireOpen();
        Objects.requireNonNull(quote, "quote");
        Objects.requireNonNull(journal, "journal");
        IssuedQuote issued = issuedQuotes.get(quote.id());
        if (issued == null || !issued.quote().equals(quote)) {
            throw new CraftException(CraftException.Reason.QUOTE_UNKNOWN,
                    "quote was not issued by this service or has already been consumed");
        }
        if (System.currentTimeMillis() - issued.createdAtMillis() > quoteTtlMillis) {
            issuedQuotes.remove(quote.id());
            throw new CraftException(CraftException.Reason.QUOTE_EXPIRED,
                    "quote expired: " + quote.id());
        }
        StationKey stationKey = new StationKey(quote.playerId(), quote.recipe().station());
        if (active.containsKey(stationKey)) {
            throw new CraftException(CraftException.Reason.BUSY,
                    "player already has a running craft at station " + quote.recipe().station());
        }

        try {
            journal.begin();
        } catch (RuntimeException error) {
            String compensation = compensateQuietly(journal, "begin", quote.id());
            throw new CraftException(CraftException.Reason.TRANSACTION_FAILED,
                    "craft begin failed: " + message(error) + compensation, error);
        } finally {
            // begin 无论成功或失败都消费报价，防止部分副作用后的重放。
            issuedQuotes.remove(quote.id());
        }

        // 只有默认背包 journal 能导出可还原快照；自定义 journal 自行负责持久化。
        if (journalStore != null && journal instanceof SimpleCraftJournal simple) {
            journalStore.write(quote.id(), quote, simple.snapshot());
        }

        SimpleCraftSession session = new SimpleCraftSession(
                UUID.randomUUID(), quote, System.currentTimeMillis());
        sessions.put(session.id(), session);
        sessionJournals.put(session.id(), journal);
        active.put(stationKey, session);
        trimHistory();
        fireStarted(session);
        if (quote.durationTicks() == 0) {
            completeInternal(session);
        } else {
            session.attach(api.scheduler().delay(quote.durationTicks(), () -> {
                synchronized (this) {
                    if (!closed && session.state() == CraftSessionState.RUNNING) {
                        completeInternal(session);
                    }
                }
            }));
        }
        return session;
    }

    @Override
    public synchronized Optional<CraftSession> session(UUID sessionId) {
        return Optional.ofNullable(sessions.get(sessionId));
    }

    @Override
    public synchronized Optional<CraftSession> active(UUID playerId, String station) {
        return Optional.ofNullable(active.get(new StationKey(playerId, station)));
    }

    @Override
    public synchronized List<CraftSession> activeAtStation(String stationId) {
        Objects.requireNonNull(stationId, "stationId");
        List<CraftSession> running = new ArrayList<>();
        for (Map.Entry<StationKey, SimpleCraftSession> entry : active.entrySet()) {
            if (entry.getKey().station().equals(stationId)
                    && entry.getValue().state() == CraftSessionState.RUNNING) {
                running.add(entry.getValue());
            }
        }
        return List.copyOf(running);
    }

    @Override
    public synchronized CraftSession cancel(UUID sessionId) {
        requireMainThread();
        requireOpen();
        SimpleCraftSession session = requireSession(sessionId);
        requireRunning(session);
        return cancelInternal(session);
    }

    @Override
    public synchronized int cancelAtStation(String stationId) {
        requireMainThread();
        requireOpen();
        Objects.requireNonNull(stationId, "stationId");
        List<SimpleCraftSession> running = new ArrayList<>();
        for (Map.Entry<StationKey, SimpleCraftSession> entry : active.entrySet()) {
            if (entry.getKey().station().equals(stationId)
                    && entry.getValue().state() == CraftSessionState.RUNNING) {
                running.add(entry.getValue());
            }
        }
        running.forEach(this::cancelInternal);
        return running.size();
    }

    @Override
    public synchronized CraftSession complete(UUID sessionId) {
        requireMainThread();
        requireOpen();
        SimpleCraftSession session = requireSession(sessionId);
        requireRunning(session);
        if (System.currentTimeMillis() < session.readyAtMillis()) {
            throw new CraftException(CraftException.Reason.SESSION_NOT_READY,
                    "craft session is still running: " + sessionId);
        }
        return completeInternal(session);
    }

    /** 玩家退出、死亡或切世界时调用，返回已取消的会话数。 */
    public synchronized int cancelPlayer(UUID playerId) {
        List<SimpleCraftSession> running = new ArrayList<>();
        for (SimpleCraftSession session : sessions.values()) {
            if (session.state() == CraftSessionState.RUNNING
                    && session.playerId().equals(playerId)) {
                running.add(session);
            }
        }
        running.forEach(this::cancelInternal);
        return running.size();
    }

    /** 模块关闭时取消所有读条，并尽力回滚。 */
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        List<SimpleCraftSession> running = sessions.values().stream()
                .filter(session -> session.state() == CraftSessionState.RUNNING)
                .toList();
        running.forEach(this::cancelInternal);
        issuedQuotes.clear();
    }

    public synchronized int runningSessions() {
        return active.size();
    }

    /**
     * 启动期恢复残留快照：在线玩家直接退回事务前背包与经验，离线快照改名保留。
     *
     * <p>只处理默认背包 journal 写的文件；自定义 journal 的持久化由业务自行负责。</p>
     */
    public synchronized String recoverJournals() {
        if (journalStore == null) {
            return "recovered=0, orphaned=0, failed=0, pending=0, disabled";
        }
        return journalStore.recover().summary();
    }

    /**
     * 玩家登录后恢复属于他的残留快照；启动期玩家不在线，只有这里能真正回滚。
     *
     * @return 恢复条数，0 表示没有待处理快照
     */
    public synchronized int recoverJournalsFor(Player player) {
        if (journalStore == null) {
            return 0;
        }
        return journalStore.recoverFor(player);
    }

    private CraftSession completeInternal(SimpleCraftSession session) {
        StationKey key = new StationKey(session.playerId(), session.station());
        try {
            boolean success;
            String quality;
            try {
                QualityRoll qualityRoll = api.services().require(QualityRoll.class);
                success = qualityRoll.success(session.quote().successChance());
                quality = success ? qualityRoll.roll(session.quote().qualityWeights()) : "";
            } catch (RuntimeException error) {
                String rollback = rollbackQuietly(session);
                session.finish(CraftSessionState.FAILED, "",
                        "quality/success roll failed: " + message(error) + rollback);
                return session;
            }
            if (!success) {
                String rollback = rollbackQuietly(session);
                session.finish(CraftSessionState.FAILED, "",
                        "success chance roll failed" + rollback);
                return session;
            }
            // QualityRoll 是业务可替换服务；返回权重表之外的档位属于实现违约，
            // 不能静默按“无专属产物”结算，否则配方会产出未配置的档位。
            if (!session.quote().qualityWeights().containsKey(quality)) {
                String rollback = rollbackQuietly(session);
                session.finish(CraftSessionState.FAILED, "",
                        "quality roll returned unknown quality: " + quality + rollback);
                return session;
            }
            try {
                sessionJournal(session).commit(quality);
            } catch (RuntimeException error) {
                String compensation = compensateQuietly(sessionJournal(session),
                        "commit", session.quote().id());
                session.finish(CraftSessionState.FAILED, quality,
                        "craft commit failed: " + message(error) + compensation);
                return session;
            }
            session.finish(CraftSessionState.COMPLETED, quality, "");
            return session;
        } finally {
            active.remove(key, session);
            deleteJournal(session, sessionJournals.remove(session.id()));
            fireFinished(session);
        }
    }

    private CraftJournal sessionJournal(SimpleCraftSession session) {
        CraftJournal journal = sessionJournals.get(session.id());
        if (journal == null) {
            throw new IllegalStateException("craft session journal missing: " + session.id());
        }
        return journal;
    }

    /** 会话终结后删除持久化快照；自定义 journal 没有快照文件。 */
    private void deleteJournal(SimpleCraftSession session, CraftJournal journal) {
        if (journalStore != null && journal instanceof SimpleCraftJournal) {
            journalStore.delete(session.quote().id());
        }
    }

    private SimpleCraftSession cancelInternal(SimpleCraftSession session) {
        String rollback = rollbackQuietly(session);
        if (rollback.isEmpty()) {
            session.finish(CraftSessionState.CANCELLED, session.quality(), "");
        } else {
            session.finish(CraftSessionState.FAILED, session.quality(),
                    "craft rollback failed" + rollback);
        }
        active.remove(new StationKey(session.playerId(), session.station()), session);
        deleteJournal(session, sessionJournals.remove(session.id()));
        fireFinished(session);
        return session;
    }

    /** 会话进入 RUNNING、工位锁占用后通知下游；监听器异常不影响启动。 */
    private void fireStarted(SimpleCraftSession session) {
        try {
            Bukkit.getPluginManager().callEvent(new CraftSessionStartedEvent(session));
        } catch (RuntimeException | Error error) {
            logger.log(Level.WARNING,
                    "Craft start listener failed for session " + session.id(), error);
        }
    }

    /**
     * 会话终态统一出口：状态已落定、工位锁已释放后再通知下游。
     *
     * <p>监听器异常只记日志，不影响已完成的结算；关闭期取消同样走这里，
     * 此时监听器若再调用服务只会得到 SERVICE_CLOSED，不会破坏回滚结果。</p>
     */
    private void fireFinished(SimpleCraftSession session) {
        if (!session.state().terminal()) {
            return;
        }
        try {
            Bukkit.getPluginManager().callEvent(new CraftSessionFinishedEvent(session));
        } catch (RuntimeException | Error error) {
            logger.log(Level.WARNING,
                    "Craft finish listener failed for session " + session.id(), error);
        }
    }

    private String rollbackQuietly(SimpleCraftSession session) {
        try {
            sessionJournal(session).rollback();
            return "";
        } catch (RuntimeException error) {
            logger.log(Level.WARNING, "Craft rollback failed for session " + session.id(), error);
            return "; rollback failed: " + message(error);
        }
    }

    private String compensateQuietly(CraftJournal journal, String phase, UUID quoteId) {
        try {
            journal.compensate();
            return "";
        } catch (RuntimeException compensationError) {
            logger.log(Level.WARNING, "Craft compensation failed after " + phase
                    + " for quote " + quoteId, compensationError);
            return "; compensate failed: " + message(compensationError);
        }
    }

    private SimpleCraftSession requireSession(UUID sessionId) {
        SimpleCraftSession session = sessions.get(sessionId);
        if (session == null) {
            throw new CraftException(CraftException.Reason.SESSION_NOT_FOUND,
                    "craft session not found: " + sessionId);
        }
        return session;
    }

    private void requireRunning(SimpleCraftSession session) {
        if (session.state() != CraftSessionState.RUNNING) {
            throw new CraftException(CraftException.Reason.SESSION_NOT_RUNNING,
                    "craft session is not running: " + session.id() + ", state=" + session.state());
        }
    }

    private UnlockService unlocks() {
        return api.services().require(UnlockService.class);
    }

    private void purgeExpiredQuotes() {
        long now = System.currentTimeMillis();
        Iterator<IssuedQuote> iterator = issuedQuotes.values().iterator();
        while (iterator.hasNext()) {
            if (now - iterator.next().createdAtMillis() > quoteTtlMillis) {
                iterator.remove();
            }
        }
    }

    private void trimHistory() {
        if (sessions.size() <= historyMaximum) {
            return;
        }
        Iterator<Map.Entry<UUID, SimpleCraftSession>> iterator = sessions.entrySet().iterator();
        while (sessions.size() > historyMaximum && iterator.hasNext()) {
            Map.Entry<UUID, SimpleCraftSession> entry = iterator.next();
            if (entry.getValue().state().terminal()) {
                sessionJournals.remove(entry.getKey());
                iterator.remove();
            }
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new CraftException(CraftException.Reason.SERVICE_CLOSED,
                    "craft service is closed");
        }
    }

    private static void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("craft service must run on the Bukkit main thread");
        }
    }

    private static String message(RuntimeException error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private record StationKey(UUID playerId, String station) {
    }

    private record IssuedQuote(CraftQuote quote, long createdAtMillis) {
    }
}
