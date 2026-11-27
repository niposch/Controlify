package dev.isxander.controlify.api.vmousesnapping;

import java.util.Set;
import java.util.function.Consumer;

/**
 * An interface to implement by gui components to define snap points for virtual mouse snapping.
 * Can also be implemented in a mixin to improve compatibility.
 */
public interface ISnapBehaviour {
    default void controlify$collectSnapPoints(Consumer<SnapPoint> consumer) {
        for (SnapPoint point : getSnapPoints()) {
            consumer.accept(point);
        }
    }

    /**
     * Collects only the centres of real inventory item slots (never buttons, tabs or other widgets).
     * Used for gentle settle-on-lift snapping with trackpads.
     */
    default void controlify$collectItemSlotPoints(Consumer<SnapPoint> consumer) {
    }

    @Deprecated
    default Set<SnapPoint> getSnapPoints() {
        return Set.of();
    }
}
