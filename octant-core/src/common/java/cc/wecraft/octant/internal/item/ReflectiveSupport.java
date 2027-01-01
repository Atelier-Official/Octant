package cc.wecraft.octant.internal.item;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;

/**
 * 物品 provider 的反射小工具。
 *
 * <p>P4 不为 8 家物品插件引入编译依赖，provider 通过插件自己的类加载器
 * 查找类和方法。反射只在模块装配或首次调用时发生，不在每次事件里查类；
 * 任一厂商 API 变更都只影响对应 provider，不影响 item 内核。</p>
 */
final class ReflectiveSupport {

    private ReflectiveSupport() {
    }

    static Class<?> type(Plugin owner, String className) throws ClassNotFoundException {
        ClassLoader loader = owner.getClass().getClassLoader();
        return Class.forName(className, false, loader);
    }

    static Object staticField(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getField(name);
        return field.get(null);
    }

    static Method method(Class<?> owner, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        return owner.getMethod(name, parameterTypes);
    }

    static Object invoke(Method method, Object target, Object... args)
            throws ReflectiveOperationException {
        return method.invoke(target, args);
    }

    static Optional<ItemStack> stack(Object raw) {
        if (!(raw instanceof ItemStack stack) || stack.getType() == Material.AIR) {
            return Optional.empty();
        }
        return Optional.of(stack.clone());
    }

    static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }
}
