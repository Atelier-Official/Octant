package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.action.ActionContext;
import cc.wecraft.octant.api.action.ActionTarget;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 内置目标解析。
 *
 * <p>只返回存活 LivingEntity；所有距离判断都在世界线程完成。marker 暂未实现，
 * 返回空列表，让上层给出 TARGET_MISSING。</p>
 */
final class TargetResolver {

    List<LivingEntity> resolve(Player caster, ActionContext context, ActionTarget target, int cap) {
        if (context.targetId() != null) {
            Entity entity = caster.getServer().getEntity(context.targetId());
            if (entity instanceof LivingEntity living && living.isValid()) {
                return List.of(living);
            }
            return List.of();
        }
        World world = caster.getWorld();
        if (!context.worldName().isBlank() && !world.getName().equals(context.worldName())) {
            return List.of();
        }
        String type = target.type();
        return switch (type) {
            case "self" -> List.of(caster);
            case "nearby" -> nearby(world, caster.getLocation(), target.range(), cap, caster, target);
            case "ray" -> ray(caster, target, cap);
            case "area" -> area(caster, target, cap);
            case "party" -> party(caster, target, cap);
            case "marker" -> List.of();
            default -> List.of();
        };
    }

    private List<LivingEntity> nearby(
            World world,
            Location center,
            double range,
            int cap,
            Player caster,
            ActionTarget target) {
        Collection<Entity> entities = world.getNearbyEntities(center, range, range, range,
                entity -> entity instanceof LivingEntity living
                        && living.isValid()
                        && !living.equals(caster));
        List<LivingEntity> result = new ArrayList<>();
        for (Entity entity : entities) {
            result.add((LivingEntity) entity);
        }
        result.sort(Comparator.comparingDouble(entity -> entity.getLocation().distanceSquared(center)));
        return limit(result, cap);
    }

    private List<LivingEntity> ray(Player caster, ActionTarget target, int cap) {
        Location eye = caster.getEyeLocation();
        Vector direction = eye.getDirection().normalize();
        RayTraceResult entityHit = caster.getWorld().rayTraceEntities(
                eye, direction, target.range(), 0.35D,
                entity -> entity instanceof LivingEntity living
                        && living.isValid()
                        && !living.equals(caster));
        if (entityHit == null || !(entityHit.getHitEntity() instanceof LivingEntity living)) {
            return List.of();
        }
        if (!target.throughWall()) {
            RayTraceResult blockHit = caster.getWorld().rayTraceBlocks(
                    eye, direction, target.range(), FluidCollisionMode.NEVER, true);
            if (blockHit != null && blockHit.getHitPosition() != null
                    && entityHit.getHitPosition() != null
                    && blockHit.getHitPosition().distance(entityHit.getHitPosition()) < 0.95D) {
                return List.of();
            }
        }
        return List.of(living);
    }

    private List<LivingEntity> area(Player caster, ActionTarget target, int cap) {
        Location center = switch (target.center()) {
            case "ray-hit" -> {
                Location hit = rayLocation(caster, target.range());
                yield hit != null ? hit : caster.getLocation();
            }
            case "target" -> caster.getLocation();
            default -> caster.getLocation();
        };
        if (center == null) {
            return List.of();
        }
        return nearby(center.getWorld(), center, target.radius(), cap, caster, target);
    }

    private Location rayLocation(Player caster, double range) {
        RayTraceResult blockHit = caster.getWorld().rayTraceBlocks(
                caster.getEyeLocation(),
                caster.getEyeLocation().getDirection().normalize(),
                range,
                FluidCollisionMode.NEVER,
                true);
        if (blockHit == null || blockHit.getHitPosition() == null) {
            return null;
        }
        return blockHit.getHitPosition().toLocation(caster.getWorld());
    }

    private List<LivingEntity> party(Player caster, ActionTarget target, int cap) {
        Team team = caster.getScoreboard().getEntryTeam(caster.getName());
        if (team == null) {
            return List.of(caster);
        }
        List<LivingEntity> result = new ArrayList<>();
        for (String entry : team.getEntries()) {
            Player player = caster.getServer().getPlayerExact(entry);
            if (player != null
                    && player.isValid()
                    && player.getWorld().equals(caster.getWorld())
                    && player.getLocation().distanceSquared(caster.getLocation()) <= target.range() * target.range()) {
                result.add(player);
            }
        }
        result.sort(Comparator.comparingDouble(entity -> entity.getLocation().distanceSquared(caster.getLocation())));
        return limit(result, cap);
    }

    private List<LivingEntity> limit(List<LivingEntity> source, int cap) {
        if (source.size() <= cap) {
            return List.copyOf(source);
        }
        return List.copyOf(source.subList(0, cap));
    }
}
