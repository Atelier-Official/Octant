package cc.wecraft.octant.bench;

import cc.wecraft.octant.api.animation.AnimationDefinition;
import cc.wecraft.octant.api.animation.AnimationKeyframe;
import cc.wecraft.octant.api.animation.AnimationTrack;
import cc.wecraft.octant.api.animation.Easing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 固定基准夹具：与 {@code examples/lint/clean} 并列的确定性输入，只在代码里构造，
 * 不依赖时间、随机数、文件系统顺序或网络。
 */
final class BenchFixtures {

    private BenchFixtures() {
    }

    static Map<String, Object> map(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int index = 0; index + 1 < pairs.length; index += 2) {
            out.put((String) pairs[index], pairs[index + 1]);
        }
        return out;
    }

    /**
     * 23 个根阶段覆盖内置 23 种阶段类型的技能文档：
     * repeat / probability / condition 带最小嵌套子管线，因此含嵌套阶段总数为 27。
     */
    static Map<String, Object> twentyThreeRootStageDocument() {
        List<Object> pipeline = new ArrayList<>();
        pipeline.add(map("damage", map("amount", 6.5)));
        pipeline.add(map("heal", map("amount", 4)));
        pipeline.add(map("potion", map("effect", "speed", "duration", "10t")));
        pipeline.add(map("knockback", map("strength", 1.2)));
        pipeline.add(map("particle", map("preset", "flame-ring")));
        pipeline.add(map("sound", map("key", "entity.blaze.shoot")));
        pipeline.add(map("message", map("text", "命中 {target}")));
        pipeline.add(map("title", map("title", "连击", "subtitle", "{player}")));
        pipeline.add(map("actionbar", map("text", "能量 {energy}")));
        pipeline.add(map("command", map("command", "say bench")));
        pipeline.add(map("give-item", map("material", "emerald", "amount", 1)));
        pipeline.add(map("take-item", map("material", "emerald", "amount", 1)));
        pipeline.add(map("teleport", map("mode", "forward")));
        pipeline.add(map("spawn-entity", map("type", "zombie")));
        pipeline.add(map("projectile", map("type", "arrow")));
        pipeline.add(map("ray", map("range", 8)));
        pipeline.add(map("area", map("radius", 3)));
        pipeline.add(map("delay", map("duration", "5t")));
        pipeline.add(map("require", map("condition", "energy >= 10")));
        pipeline.add(map("set-var", map("name", "combo", "value", "level + 1")));
        pipeline.add(map("repeat", map("times", 2, "interval", "5t",
                "pipeline", List.of(map("damage", map("amount", 2))))));
        pipeline.add(map("probability", map("chance", 0.5,
                "pipeline", List.of(map("heal", map("amount", 1))))));
        pipeline.add(map("condition", map(
                "condition", "combo >= 0",
                "then", List.of(map("set-var", map("name", "combo", "value", "combo + 1"))),
                "else", List.of(map("message", map("text", "else"))))));

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("trigger", map("type", "right-click"));
        document.put("cost", map("cooldown", "2s", "energy", 20, "permission", "octant.skill.bench"));
        document.put("target", map("type", "nearby", "range", 8, "radius", 3, "max-targets", 4));
        document.put("pipeline", List.copyOf(pipeline));
        return document;
    }

    /** 与 clean 夹具同形的双轨时间线：24 tick、3+2 个关键帧、三种缓动。 */
    static AnimationDefinition animationDefinition() {
        AnimationTrack radius = new AnimationTrack("radius", List.of(
                new AnimationKeyframe(0L, 0.5D),
                new AnimationKeyframe(12L, 1.8D, Easing.EASE_OUT),
                new AnimationKeyframe(24L, 2.4D, Easing.EASE_IN_OUT)));
        AnimationTrack glow = new AnimationTrack("glow", List.of(
                new AnimationKeyframe(0L, 0.0D),
                new AnimationKeyframe(24L, 1.0D, Easing.EASE_IN)));
        return new AnimationDefinition("bench:cast", 24L, false, 10, List.of(radius, glow));
    }
}
