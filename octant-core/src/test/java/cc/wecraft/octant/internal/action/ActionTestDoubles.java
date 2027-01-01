package cc.wecraft.octant.internal.action;

import cc.wecraft.octant.api.OctantScheduler;
import cc.wecraft.octant.api.OctantTask;
import cc.wecraft.octant.api.action.ActionEnergyProvider;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * action 相关单测的动态代理替身：所有实体只在方法被调用时按需应答，
 * 不依赖 CraftBukkit 服务端。
 */
final class ActionTestDoubles {

    private ActionTestDoubles() {
    }

    static final class Messages {
        final List<String> sent = new ArrayList<>();
    }

    static final class Energy implements ActionEnergyProvider {
        private final double amount;
        int consumed;
        boolean consumeResult = true;

        Energy(double amount) {
            this.amount = amount;
        }

        @Override
        public double available(UUID casterId) {
            return amount;
        }

        @Override
        public boolean consume(UUID casterId, int amount) {
            consumed += amount;
            return consumeResult;
        }
    }

    static final class RecordingPlayer {
        final Player player;
        final List<String> messages;
        final UUID id;

        RecordingPlayer(Player player, List<String> messages, UUID id) {
            this.player = player;
            this.messages = messages;
            this.id = id;
        }
    }

    static RecordingPlayer player(UUID id, String name, double health, double maxHealth,
                                  int food, int level, boolean sneaking, boolean onGround, String worldName) {
        List<String> messages = new ArrayList<>();
        World world = world(worldName);
        AttributeInstance maxAttribute = attribute(maxHealth);
        Player proxy = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (self, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectMethod(self, method, args, "FakePlayer");
                    }
                    switch (method.getName()) {
                        case "getUniqueId":
                            return id;
                        case "getName":
                            return name;
                        case "getHealth":
                            return health;
                        case "getMaxHealth":
                            return maxHealth;
                        case "getAttribute":
                            return Attribute.MAX_HEALTH.equals(args[0]) ? maxAttribute : null;
                        case "getFoodLevel":
                            return food;
                        case "getLevel":
                            return level;
                        case "isSneaking":
                            return sneaking;
                        case "isOnGround":
                            return onGround;
                        case "getWorld":
                            return world;
                        case "getType":
                            return EntityType.PLAYER;
                        case "getScoreboardTags":
                            return Set.of();
                        case "isValid":
                            return true;
                        case "isOnline":
                            return true;
                        case "hasPermission":
                            return true;
                        case "sendMessage":
                            if (args != null && args.length == 1 && args[0] instanceof String text) {
                                messages.add(text);
                            }
                            return null;
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
        return new RecordingPlayer(proxy, messages, id);
    }

    static LivingEntity living(UUID id, EntityType type, double health, double maxHealth, Set<String> tags) {
        AttributeInstance maxAttribute = attribute(maxHealth);
        return (LivingEntity) Proxy.newProxyInstance(
                LivingEntity.class.getClassLoader(), new Class<?>[]{LivingEntity.class},
                (self, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectMethod(self, method, args, "FakeEntity");
                    }
                    switch (method.getName()) {
                        case "getUniqueId":
                            return id;
                        case "getType":
                            return type;
                        case "getHealth":
                            return health;
                        case "getMaxHealth":
                            return maxHealth;
                        case "getAttribute":
                            return Attribute.MAX_HEALTH.equals(args[0]) ? maxAttribute : null;
                        case "getScoreboardTags":
                            return tags;
                        case "getName":
                            return type.name();
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
    }

    static World world(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(), new Class<?>[]{World.class},
                (self, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectMethod(self, method, args, "FakeWorld");
                    }
                    if ("getName".equals(method.getName())) {
                        return name;
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    static AttributeInstance attribute(double value) {
        return (AttributeInstance) Proxy.newProxyInstance(
                AttributeInstance.class.getClassLoader(), new Class<?>[]{AttributeInstance.class},
                (self, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return objectMethod(self, method, args, "FakeAttribute");
                    }
                    if ("getValue".equals(method.getName())) {
                        return value;
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    static OctantScheduler noopScheduler() {
        return new OctantScheduler() {
            @Override
            public OctantTask sync(Runnable task) {
                task.run();
                return doneTask();
            }

            @Override
            public OctantTask async(Runnable task) {
                task.run();
                return doneTask();
            }

            @Override
            public OctantTask delay(long delayTicks, Runnable task) {
                // 测试只覆盖同步阶段；延迟回调不在此执行器里推进。
                return doneTask();
            }

            @Override
            public OctantTask timer(long delayTicks, long periodTicks, Runnable task) {
                return doneTask();
            }

            @Override
            public void cancelAll() {
            }
        };
    }

    private static OctantTask doneTask() {
        return new OctantTask() {
            private boolean cancelled;
            private boolean done = true;

            @Override
            public void cancel() {
                cancelled = true;
                done = true;
            }

            @Override
            public boolean isCancelled() {
                return cancelled;
            }

            @Override
            public boolean isDone() {
                return done;
            }
        };
    }

    private static Object objectMethod(Object proxy, java.lang.reflect.Method method, Object[] args, String label) {
        return switch (method.getName()) {
            case "toString" -> label;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> null;
        };
    }

    static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0F;
        }
        return 0.0D;
    }
}
