package cc.wecraft.octant.internal.economy;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 经济适配用的最小反射工具。
 *
 * <p>Octant 对第三方插件零硬依赖，Vault 与 PlayerPoints 都不能写进编译期
 * classpath；同时 Bukkit 的插件类加载器是隔离的，必须用宿主插件自己的
 * 类加载器去加载接口类，才能和 ServicesManager 里注册的 Class 对上。</p>
 */
final class ReflectionSupport {

    private ReflectionSupport() {
    }

    /** 用宿主插件的类加载器加载类；插件未启用或类不存在时返回 {@code null}。 */
    static Class<?> typeFrom(Plugin owner, String className) {
        if (owner == null || !owner.isEnabled()) {
            return null;
        }
        try {
            return Class.forName(className, false, owner.getClass().getClassLoader());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 从 ServicesManager 取指定接口的 provider；没有注册时返回 {@code null}。 */
    static Object service(Class<?> serviceType) {
        if (serviceType == null) {
            return null;
        }
        RegisteredServiceProvider<?> registration = Bukkit.getServicesManager().getRegistration(serviceType);
        return registration == null ? null : registration.getProvider();
    }

    /**
     * 按“方法名 + 参数个数 + 参数可赋值”查找方法。
     *
     * <p>Vault 的 Economy 有大量重载（String/OfflinePlayer、带/不带 world），
     * 这里不写死签名，避免换 Vault 分支版本时精确匹配失败。</p>
     */
    static Object invoke(Object target, String name, Object... args) {
        if (target == null) {
            throw new IllegalStateException("target is null for " + name);
        }
        Object[] safeArgs = args == null ? new Object[0] : args;
        for (Method method : target.getClass().getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != safeArgs.length) {
                continue;
            }
            if (!assignable(method.getParameterTypes(), safeArgs)) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(target, safeArgs);
            } catch (InvocationTargetException error) {
                throw new IllegalStateException(name + " failed: "
                        + (error.getCause() == null ? error : error.getCause()), error.getCause());
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(name + " is not invokable", error);
            }
        }
        throw new IllegalStateException("no method " + name + "/" + safeArgs.length + " on "
                + target.getClass().getName());
    }

    /** 读 public 字段（Vault 的 EconomyResponse 用 public final 字段暴露结果）。 */
    static Object field(Object target, String name) {
        try {
            Field field = target.getClass().getField(name);
            return field.get(target);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static boolean assignable(Class<?>[] types, Object[] args) {
        for (int i = 0; i < types.length; i++) {
            if (!matches(types[i], args[i])) {
                return false;
            }
        }
        return true;
    }

    private static boolean matches(Class<?> type, Object arg) {
        if (arg == null) {
            return !type.isPrimitive();
        }
        if (type.isPrimitive()) {
            if (type == double.class) {
                return arg instanceof Double;
            }
            if (type == float.class) {
                return arg instanceof Float;
            }
            if (type == int.class) {
                return arg instanceof Integer;
            }
            if (type == long.class) {
                return arg instanceof Long;
            }
            if (type == boolean.class) {
                return arg instanceof Boolean;
            }
            return false;
        }
        return type.isInstance(arg);
    }
}
