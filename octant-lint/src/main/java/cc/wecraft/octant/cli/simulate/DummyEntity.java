package cc.wecraft.octant.cli.simulate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 纯内存虚拟实体：只保留伤害/治疗/表达式上下文需要的标量状态。
 */
final class DummyEntity {

    final UUID id;
    final String name;
    final String type;
    final double maxHealth;
    double health;
    boolean alive;
    int foodLevel = 20;
    int level = 30;
    boolean sneaking = false;
    boolean onGround = true;
    final List<String> tags = new ArrayList<>();

    DummyEntity(UUID id, String name, String type, double maxHealth, double health) {
        this.id = id;
        this.name = name;
        this.type = type;
        this.maxHealth = maxHealth;
        this.health = Math.max(0.0D, Math.min(maxHealth, health));
        this.alive = this.health > 0.0D;
    }

    double damage(double amount) {
        if (!alive || amount <= 0.0D || !Double.isFinite(amount)) {
            return 0.0D;
        }
        double before = health;
        health = Math.max(0.0D, health - amount);
        if (health <= 0.0D) {
            alive = false;
        }
        return before - health;
    }

    double heal(double amount) {
        if (!alive || amount == 0.0D || !Double.isFinite(amount)) {
            return 0.0D;
        }
        double before = health;
        health = Math.max(0.0D, Math.min(maxHealth, health + amount));
        if (health <= 0.0D) {
            alive = false;
        }
        return health - before;
    }
}
