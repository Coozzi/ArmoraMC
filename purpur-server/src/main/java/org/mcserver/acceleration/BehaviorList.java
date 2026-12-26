package org.mcserver.acceleration;

import java.util.Map;
import java.util.Set;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;

/**
 * The behaviors of a brain as plain arrays, in the order in which its nested maps return them. A villager walks through all of its
 * behaviors twice per tick, but the maps only change when the brain is built. The brain makes a new list after a change.
 *
 * <p>Off unless {@code -Darmoramc.flatBehaviorLists=true} is set. A plugin that changes the private maps of a brain by reflection
 * would go unnoticed.
 */
public final class BehaviorList<E extends LivingEntity> {
    public static final boolean ENABLED = Boolean.getBoolean("armoramc.flatBehaviorLists");

    /** The activity of each group. The same activity has a group for every priority. */
    public final Activity[] activities;
    public final BehaviorControl<? super E>[][] behaviors;

    @SuppressWarnings("unchecked")
    public BehaviorList(final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> byPriority) {
        final int groups = byPriority.values().stream().mapToInt(Map::size).sum();
        this.activities = new Activity[groups];
        this.behaviors = (BehaviorControl<? super E>[][]) new BehaviorControl<?>[groups][];
        int i = 0;
        for (final Map<Activity, Set<BehaviorControl<? super E>>> byActivity : byPriority.values()) {
            for (final Map.Entry<Activity, Set<BehaviorControl<? super E>>> group : byActivity.entrySet()) {
                this.activities[i] = group.getKey();
                this.behaviors[i++] = (BehaviorControl<? super E>[]) group.getValue().toArray(new BehaviorControl<?>[0]);
            }
        }
    }
}
