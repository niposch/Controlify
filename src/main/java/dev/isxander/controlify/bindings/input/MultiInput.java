package dev.isxander.controlify.bindings.input;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.isxander.controlify.controller.input.ControllerStateView;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Combines multiple {@link Input} bindings using OR logic so any of them triggers the action.
 */
public record MultiInput(List<Input> inputs) implements Input {
    public static final String INPUT_ID = "multi";

    public static final MapCodec<MultiInput> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Codec.list(Codec.lazyInitialized(() -> Input.CODEC)).fieldOf("inputs").forGetter(MultiInput::inputs)
    ).apply(instance, MultiInput::new));

    public MultiInput {
        inputs = List.copyOf(inputs);
    }

    @Override
    public float state(ControllerStateView state) {
        float max = 0f;
        for (Input input : inputs) {
            float v = input.state(state);
            if (v > max) {
                max = v;
            }
        }
        return max;
    }

    @Override
    public List<Identifier> getRelevantInputs() {
        Set<Identifier> relevant = new LinkedHashSet<>();
        for (Input input : inputs) {
            relevant.addAll(input.getRelevantInputs());
        }
        return List.copyOf(relevant);
    }

    @Override
    public InputType<?> type() {
        return InputType.MULTI;
    }

    /** Flattens any {@link Input} into its leaf non-empty inputs. */
    public static List<Input> flatten(Input input) {
        if (input == null || input instanceof EmptyInput) {
            return List.of();
        }
        if (input instanceof MultiInput multi) {
            List<Input> result = new ArrayList<>();
            for (Input sub : multi.inputs()) {
                result.addAll(flatten(sub));
            }
            return result;
        }
        return List.of(input);
    }

    /** Adds {@code added} as an alternate binding to {@code existing}, deduplicating and simplifying. */
    public static Input combine(Input existing, Input added) {
        Set<Input> combined = new LinkedHashSet<>();
        combined.addAll(flatten(existing));
        combined.addAll(flatten(added));
        if (combined.isEmpty()) {
            return EmptyInput.INSTANCE;
        }
        if (combined.size() == 1) {
            return combined.iterator().next();
        }
        return new MultiInput(List.copyOf(combined));
    }
}
