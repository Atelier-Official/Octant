package cc.wecraft.octant.cli.simulate;

import cc.wecraft.octant.api.action.ActionFailure;
import cc.wecraft.octant.cli.Json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次纯 JVM 模拟执行的结果：即时结果口径对齐 {@code ActionResult}，并附带虚拟目标状态、
 * 事件时间线与可选动画采样。
 */
public record SimulationResult(
        String skill,
        boolean success,
        ActionFailure failure,
        String message,
        int hits,
        int energyCost,
        long cooldownTicks,
        boolean cooldownSet,
        double energyInitial,
        double energyRemaining,
        double damageDealt,
        double healDone,
        double casterHealth,
        double casterMaxHealth,
        List<TargetState> targets,
        List<TimelineSample> timeline,
        List<String> trace,
        boolean truncated,
        Map<String, AnimationSamples> animations
) {

    public SimulationResult {
        skill = skill == null ? "" : skill;
        failure = failure == null ? ActionFailure.NONE : failure;
        message = message == null ? "" : message;
        hits = Math.max(0, hits);
        energyCost = Math.max(0, energyCost);
        cooldownTicks = Math.max(0L, cooldownTicks);
        targets = List.copyOf(targets == null ? List.of() : targets);
        timeline = List.copyOf(timeline == null ? List.of() : timeline);
        trace = List.copyOf(trace == null ? List.of() : trace);
        animations = Collections.unmodifiableMap(new LinkedHashMap<>(animations == null ? Map.of() : animations));
    }

    public record TargetState(String id, double health, double maxHealth, boolean alive) {

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            map.put("health", health);
            map.put("maxHealth", maxHealth);
            map.put("alive", alive);
            return map;
        }
    }

    public record SimEvent(String type, Map<String, Object> data) {

        public SimEvent {
            type = type == null ? "" : type;
            data = Collections.unmodifiableMap(new LinkedHashMap<>(data == null ? Map.of() : data));
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("type", type);
            map.putAll(data);
            return map;
        }

        public String formatText() {
            StringBuilder out = new StringBuilder(type);
            if (!data.isEmpty()) {
                out.append('(');
                boolean first = true;
                for (Map.Entry<String, Object> entry : data.entrySet()) {
                    if (!first) {
                        out.append(", ");
                    }
                    first = false;
                    out.append(entry.getKey()).append('=').append(display(entry.getValue()));
                }
                out.append(')');
            }
            return out.toString();
        }
    }

    public record TimelineSample(
            long tick,
            double energy,
            double casterHealth,
            List<TargetState> targets,
            List<SimEvent> events,
            Map<String, Object> variables
    ) {
        public TimelineSample {
            targets = List.copyOf(targets == null ? List.of() : targets);
            events = List.copyOf(events == null ? List.of() : events);
            variables = Collections.unmodifiableMap(new LinkedHashMap<>(variables == null ? Map.of() : variables));
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("tick", tick);
            map.put("energy", energy);
            map.put("casterHealth", casterHealth);
            List<Object> targetList = new ArrayList<>(targets.size());
            for (TargetState target : targets) {
                targetList.add(target.toMap());
            }
            map.put("targets", targetList);
            List<Object> eventList = new ArrayList<>(events.size());
            for (SimEvent event : events) {
                eventList.add(event.toMap());
            }
            map.put("events", eventList);
            map.put("vars", variables);
            return map;
        }
    }

    public record AnimationFrame(long tick, Map<String, Double> values) {
        public AnimationFrame {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values == null ? Map.of() : values));
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("tick", tick);
            map.put("values", values);
            return map;
        }
    }

    public record AnimationSamples(
            String id, long durationTicks, boolean loop, int priority, long step, List<AnimationFrame> frames) {
        public AnimationSamples {
            frames = List.copyOf(frames == null ? List.of() : frames);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            map.put("durationTicks", durationTicks);
            map.put("loop", loop);
            map.put("priority", priority);
            map.put("step", step);
            List<Object> list = new ArrayList<>(frames.size());
            for (AnimationFrame frame : frames) {
                list.add(frame.toMap());
            }
            map.put("samples", list);
            return map;
        }
    }

    public Map<String, Object> toMap(String version) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("tool", "octant-lint");
        map.put("version", version);
        map.put("command", "simulate");
        map.put("skill", skill);
        map.put("success", success);
        map.put("failure", failure.name());
        map.put("message", message);
        map.put("hits", hits);
        map.put("energyCost", energyCost);
        map.put("cooldownTicks", cooldownTicks);
        map.put("cooldownSet", cooldownSet);
        Map<String, Object> energy = new LinkedHashMap<>();
        energy.put("initial", energyInitial);
        energy.put("cost", energyCost);
        energy.put("remaining", energyRemaining);
        map.put("energy", energy);
        map.put("damageDealt", damageDealt);
        map.put("healDone", healDone);
        Map<String, Object> caster = new LinkedHashMap<>();
        caster.put("health", casterHealth);
        caster.put("maxHealth", casterMaxHealth);
        map.put("caster", caster);
        List<Object> targetList = new ArrayList<>(targets.size());
        for (TargetState target : targets) {
            targetList.add(target.toMap());
        }
        map.put("targets", targetList);
        List<Object> timelineList = new ArrayList<>(timeline.size());
        for (TimelineSample sample : timeline) {
            timelineList.add(sample.toMap());
        }
        map.put("timeline", timelineList);
        map.put("trace", trace);
        map.put("truncated", truncated);
        if (!animations.isEmpty()) {
            Map<String, Object> animationMap = new LinkedHashMap<>();
            for (Map.Entry<String, AnimationSamples> entry : animations.entrySet()) {
                animationMap.put(entry.getKey(), entry.getValue().toMap());
            }
            map.put("animations", animationMap);
        }
        return map;
    }

    public String toJson(String version) {
        return Json.stringify(toMap(version));
    }

    public String formatText() {
        StringBuilder out = new StringBuilder();
        out.append("OCTANT SIMULATE ").append(skill).append('\n');
        out.append("result: ").append(success ? "SUCCESS" : "FAILED")
                .append(" failure=").append(failure.name());
        if (!message.isEmpty()) {
            out.append(" message=").append(message);
        }
        out.append('\n');
        out.append("cost: energy=").append(energyCost)
                .append(" remaining=").append(display(energyRemaining))
                .append(" cooldownTicks=").append(cooldownTicks)
                .append(" cooldownSet=").append(cooldownSet).append('\n');
        out.append("effect: hits=").append(hits)
                .append(" damage=").append(display(damageDealt))
                .append(" heal=").append(display(healDone))
                .append(" truncated=").append(truncated).append('\n');
        if (!targets.isEmpty()) {
            out.append("targets:");
            for (TargetState target : targets) {
                out.append(' ').append(target.id()).append("=").append(display(target.health()))
                        .append('/').append(display(target.maxHealth()))
                        .append(target.alive() ? "" : "(dead)");
            }
            out.append('\n');
        }
        out.append("timeline:\n");
        for (TimelineSample sample : timeline) {
            out.append("  tick ").append(sample.tick())
                    .append(" energy=").append(display(sample.energy()))
                    .append(" caster=").append(display(sample.casterHealth())).append('/').append(display(casterMaxHealth));
            if (!sample.events().isEmpty()) {
                out.append(" events=");
                for (int index = 0; index < sample.events().size(); index++) {
                    if (index > 0) {
                        out.append("; ");
                    }
                    out.append(sample.events().get(index).formatText());
                }
            }
            if (!sample.variables().isEmpty()) {
                out.append(" vars=").append(display(sample.variables()));
            }
            out.append('\n');
        }
        if (!trace.isEmpty()) {
            out.append("trace:\n");
            for (String line : trace) {
                out.append("  ").append(line).append('\n');
            }
        }
        for (AnimationSamples animation : animations.values()) {
            out.append("animation ").append(animation.id())
                    .append(" duration=").append(animation.durationTicks())
                    .append(" loop=").append(animation.loop())
                    .append(" step=").append(animation.step()).append('\n');
            for (AnimationFrame frame : animation.frames()) {
                out.append("  tick ").append(frame.tick()).append(' ').append(display(frame.values())).append('\n');
            }
        }
        return out.toString().stripTrailing();
    }

    public static String display(Object value) {
        if (value instanceof Double number) {
            double rounded = Math.rint(number * 1_000_000.0D) / 1_000_000.0D;
            if (rounded == Math.rint(rounded) && Math.abs(rounded) < 1.0e15D) {
                return Long.toString((long) rounded);
            }
            return Double.toString(rounded);
        }
        if (value instanceof Float number) {
            return display(number.doubleValue());
        }
        if (value instanceof Map<?, ?> map) {
            StringBuilder out = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    out.append(", ");
                }
                first = false;
                out.append(entry.getKey()).append('=').append(display(entry.getValue()));
            }
            return out.append('}').toString();
        }
        if (value instanceof List<?> list) {
            StringBuilder out = new StringBuilder("[");
            for (int index = 0; index < list.size(); index++) {
                if (index > 0) {
                    out.append(", ");
                }
                out.append(display(list.get(index)));
            }
            return out.append(']').toString();
        }
        return String.valueOf(value);
    }
}
