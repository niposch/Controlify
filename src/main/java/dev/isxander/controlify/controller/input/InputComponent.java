package dev.isxander.controlify.controller.input;

import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.bindings.ControlifyBindApiImpl;
import dev.isxander.controlify.api.bind.InputBinding;
import dev.isxander.controlify.config.settings.device.DeviceSettings;
import dev.isxander.controlify.config.settings.profile.InputSettings;
import dev.isxander.controlify.controller.*;
import dev.isxander.controlify.controller.impl.ControllerStateImpl;
import dev.isxander.controlify.controller.impl.ECSComponentImpl;
import dev.isxander.controlify.controller.input.mapping.ControllerMapping;
import dev.isxander.controlify.utils.CUtil;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

public class InputComponent extends ECSComponentImpl {
    public static final Identifier ID = CUtil.rl("input");

    private final ControllerEntity controller;
    private DeviceSettings deviceSettings; // Cached reference

    private ControllerState
            stateNow = ControllerState.EMPTY,
            stateThen = ControllerState.EMPTY,
            liveStateNow = ControllerState.EMPTY;
    private DeadzoneControllerStateView
            deadzoneStateNow,
            deadzoneStateThen,
            liveDeadzoneStateNow;
    private final Set<Identifier> latchedButtonsPressed = new HashSet<>();
    private final Map<Identifier, Float> latchedTriggerPeaks = new HashMap<>(4);

    private final int buttonCount, axisCount, hatCount;
    private final Map<Identifier, DeadzoneGroup> deadzoneAxes;
    private final boolean definitelyGamepad;

    private final Map<Identifier, InputBinding> inputBindings;

    public InputComponent(
            ControllerEntity controller,
            int buttonCount, int axisCount, int hatCount,
            boolean definitelyGamepad,
            Set<DeadzoneGroup> deadzoneAxes,
            String mappingId
    ) {
        this.controller = controller;
        this.buttonCount = buttonCount;
        this.axisCount = axisCount;
        this.hatCount = hatCount;
        this.definitelyGamepad = definitelyGamepad;
        this.deadzoneAxes = deadzoneAxes.stream()
                .collect(Collectors.toMap(
                        DeadzoneGroup::name,
                        Function.identity(),
                        (x, y) -> y,
                        LinkedHashMap::new
                ));
        this.inputBindings = new LinkedHashMap<>();

        this.updateDeadzoneView();
    }

    public ControllerStateView stateNow() {
        return this.deadzoneStateNow;
    }
    public ControllerStateView stateThen() {
        return this.deadzoneStateThen;
    }

    /**
     * Live per-render-frame controller state with deadzones applied.
     * Updated every render frame by hardware drivers (and also synced on every 20 TPS tick / virtual push).
     */
    public ControllerStateView liveStateNow() {
        return this.liveDeadzoneStateNow;
    }

    public ControllerState rawStateNow() {
        return this.stateNow;
    }

    public ControllerState rawStateThen() {
        return this.stateThen;
    }

    public ControllerState rawLiveStateNow() {
        return this.liveStateNow;
    }

    /**
     * Updates the live per-render-frame controller state without advancing 20 TPS binding history,
     * while latching any digital button or trigger presses observed between ticks so quick taps
     * are never dropped on the next 20 TPS tick.
     */
    public void pushFrameState(ControllerState state) {
        ControllerMapping mapping = getDeviceMapping();
        if (mapping != null) {
            state = mapping.mapState(state);
        }

        this.liveStateNow = state;
        this.liveDeadzoneStateNow = new DeadzoneControllerStateView(this.liveStateNow, this);

        for (Identifier button : state.getButtons()) {
            if (state.isButtonDown(button)) {
                this.latchedButtonsPressed.add(button);
            }
        }

        latchTriggerAxis(state, GamepadInputs.LEFT_TRIGGER_AXIS);
        latchTriggerAxis(state, GamepadInputs.RIGHT_TRIGGER_AXIS);
    }

    private void latchTriggerAxis(ControllerState state, Identifier triggerAxis) {
        float val = state.getAxisState(triggerAxis);
        if (val > 0f) {
            this.latchedTriggerPeaks.merge(triggerAxis, val, Math::max);
        }
    }

    public void pushState(ControllerState state) {
        ControllerMapping mapping = getDeviceMapping();
        if (mapping != null) {
            state = mapping.mapState(state);
        }

        ControllerState unmergedLiveState = state;
        ControllerState effectiveTickState = mergeLatchedPresses(state);

        this.stateThen = this.stateNow;
        this.stateNow = effectiveTickState;
        this.liveStateNow = unmergedLiveState;
        this.updateDeadzoneView();

        for (InputBinding binding : this.inputBindings.values()) {
            binding.pushState(this.deadzoneStateNow);
        }
    }

    private ControllerState mergeLatchedPresses(ControllerState tickState) {
        if (this.latchedButtonsPressed.isEmpty() && this.latchedTriggerPeaks.isEmpty()) {
            return tickState;
        }

        ControllerStateImpl merged = null;
        for (Identifier latchedBtn : this.latchedButtonsPressed) {
            // Only inject a latched press if the button was NOT already down on the previous tick
            // and has already been released before this tick snapshot. This guarantees quick
            // between-tick taps are never dropped without adding any release latency to held buttons.
            if (!this.stateNow.isButtonDown(latchedBtn) && !tickState.isButtonDown(latchedBtn)) {
                if (merged == null) {
                    merged = copyState(tickState);
                }
                merged.setButton(latchedBtn, true);
            }
        }
        this.latchedButtonsPressed.clear();

        if (!this.latchedTriggerPeaks.isEmpty()) {
            float threshold = this.controller != null ? settings().buttonActivationThreshold : 0.5f;
            for (Map.Entry<Identifier, Float> entry : this.latchedTriggerPeaks.entrySet()) {
                Identifier axis = entry.getKey();
                float peak = entry.getValue();
                if (peak > threshold
                        && this.stateNow.getAxisState(axis) <= threshold
                        && tickState.getAxisState(axis) <= threshold) {
                    if (merged == null) {
                        merged = copyState(tickState);
                    }
                    merged.setAxis(axis, peak);
                }
            }
            this.latchedTriggerPeaks.clear();
        }

        return merged != null ? merged : tickState;
    }

    private static ControllerStateImpl copyState(ControllerState source) {
        ControllerStateImpl copy = new ControllerStateImpl();
        for (Identifier axis : source.getAxes()) {
            copy.setAxis(axis, source.getAxisState(axis));
            float resting = source.getAxisResting(axis);
            if (resting != 0f) {
                copy.setRestingAxis(axis, resting);
            }
        }
        for (Identifier button : source.getButtons()) {
            copy.setButton(button, source.isButtonDown(button));
        }
        for (Identifier hat : source.getHats()) {
            copy.setHat(hat, source.getHatState(hat));
        }
        return copy;
    }

    public @Nullable InputBinding getBinding(Identifier id) {
        return this.inputBindings.get(id);
    }

    public Collection<InputBinding> getAllBindings() {
        return this.inputBindings.values();
    }

    public void notifyGuiPressOutputsOfNavigate() {
        for (InputBinding binding : this.inputBindings.values()) {
            binding.guiPressed().onNavigate();
        }
    }

    public void refreshBindContexts() {
        for (InputBinding binding : this.inputBindings.values()) {
            binding.refreshContextSuppression();
        }
    }

    public void syncSessionKeyEmulations() {
        for (InputBinding binding : this.inputBindings.values()) {
            if (binding.getDigitalOutput(InputBinding.KEY_EMULATION)
                    instanceof dev.isxander.controlify.bindings.output.KeyMappingEmulationOutput emulation) {
                emulation.syncSessionEmulation();
            }
        }
    }

    @Override
    public void attach(ControllerEntity controller) {
        super.attach(controller);

        // Cache device settings reference
        this.deviceSettings = Controlify.instance().config().getSettings()
                .getOrCreateDeviceSettings(controller.uid());

        // Populate bindings
        for (InputBinding binding : ControlifyBindApiImpl.INSTANCE.provideBindsForController(controller)) {
            this.inputBindings.put(binding.id(), binding);
        }

        // Note: No need to copy bound inputs from config here since InputBindingImpl.boundInput()
        // now reads directly from the config (via inputComponent.settings().bindings.bindings)
    }

    public int buttonCount() {
        return this.buttonCount;
    }
    public int axisCount() {
        return this.axisCount;
    }
    public int hatCount() {
        return this.hatCount;
    }

    public boolean isDefinitelyGamepad() {
        return this.definitelyGamepad;
    }

    public Map<Identifier, DeadzoneGroup> getDeadzoneGroups() {
        ControllerMapping mapping = getDeviceMapping();
        if (mapping != null) {
            return mapping.deadzones();
        } else {
            return this.deadzoneAxes;
        }
    }

    private @Nullable ControllerMapping getDeviceMapping() {
        // Use cached device settings to avoid repeated lookups
        return deviceSettings.mapping;
    }

    public ControllerEntity getController() {
        return controller();
    }

    public InputSettings settings() {
        return this.controller().settings().input;
    }

    public InputSettings defaultSettings() {
        return this.controller().defaultSettings().input;
    }

    @Override
    public Identifier id() {
        return ID;
    }

    private void updateDeadzoneView() {
        this.deadzoneStateNow = new DeadzoneControllerStateView(this.stateNow, this);
        this.deadzoneStateThen = new DeadzoneControllerStateView(this.stateThen, this);
        this.liveDeadzoneStateNow = this.liveStateNow == this.stateNow
                ? this.deadzoneStateNow
                : new DeadzoneControllerStateView(this.liveStateNow, this);
    }

    Optional<Identifier> getDeadzoneForAxis(Identifier axis) {
        for (DeadzoneGroup group : this.getDeadzoneGroups().values()) {
            if (group.axes().contains(axis)) {
                return Optional.of(group.name());
            }
        }
        return Optional.empty();
    }
}
