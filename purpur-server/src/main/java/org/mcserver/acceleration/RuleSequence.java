package org.mcserver.acceleration;

import java.util.Arrays;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.condition.ConditionEvaluator;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import org.jspecify.annotations.Nullable;

/**
 * Surface rules turn stone into grass, sand, deepslate, bedrock or ore veins. The generator asks them for every block of stone in a
 * chunk, about 30,000 times. Below the surface nearly all of them cannot apply: bedrock is far below, there is no vein, and the
 * rules for the surface end above.
 *
 * <p>Such a rule can tell the next height below at which it can apply again. This sequence remembers it for each of its rules and
 * asks them only from there on. The first rule that applies still wins, so the blocks are the same. One instance per chunk.
 */
public final class RuleSequence implements RuleEvaluator {
    private final MaterialRuleContext context;
    private final RuleEvaluator[] rules;
    private final boolean[] known;
    /** No block of this column between the last height and this one, without it, can be changed by the rule. */
    private final int[] next;
    private long column;
    private int lastY = Integer.MIN_VALUE;

    public RuleSequence(final MaterialRuleContext context, final RuleEvaluator[] rules) {
        this.context = context;
        this.rules = rules;
        this.known = new boolean[rules.length];
        for (int i = 0; i < rules.length; i++) this.known[i] = rules[i].knowsBelow();
        this.next = new int[rules.length];
    }

    @Override
    public @Nullable BlockState tryApply(final int blockX, final int blockY, final int blockZ) {
        if (blockY >= this.lastY || this.column != this.context.column()) {
            this.column = this.context.column();
            Arrays.fill(this.next, Integer.MAX_VALUE);
        }
        this.lastY = blockY;
        for (int i = 0; i < this.rules.length; i++) {
            if (blockY > this.next[i]) continue;
            final BlockState state = this.rules[i].tryApply(blockX, blockY, blockZ);
            if (state != null) return state;
            if (this.known[i]) this.next[i] = this.rules[i].nextBlock(blockY - 1);
        }
        return null;
    }

    @Override
    public int nextBlock(final int blockY) {
        final boolean remembered = blockY < this.lastY && this.column == this.context.column();
        int best = ConditionEvaluator.NOWHERE;
        for (int i = 0; i < this.rules.length; i++) {
            if (!this.known[i]) return blockY;
            final int rule = remembered && this.next[i] < blockY ? this.next[i] : this.rules[i].nextBlock(blockY);
            if (rule >= blockY) return blockY;
            best = Math.max(best, rule);
        }
        return best;
    }

    @Override
    public boolean knowsBelow() {
        return true;
    }
}
