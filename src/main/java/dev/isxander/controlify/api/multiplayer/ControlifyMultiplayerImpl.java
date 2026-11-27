package dev.isxander.controlify.api.multiplayer;

import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.InputMode;
import dev.isxander.controlify.bindings.ControlifyBindings;
import dev.isxander.controlify.config.settings.profile.ProfileSettings;
import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.controller.id.ControllerType;
import dev.isxander.controlify.controller.impl.ControllerStateImpl;
import dev.isxander.controlify.controller.info.ControllerInfo;
import dev.isxander.controlify.controller.info.DriverNameComponent;
import dev.isxander.controlify.controller.info.GUIDComponent;
import dev.isxander.controlify.controller.info.UIDComponent;
import dev.isxander.controlify.controller.input.DeadzoneGroup;
import dev.isxander.controlify.controller.input.GamepadInputs;
import dev.isxander.controlify.controller.input.InputComponent;
import dev.isxander.controlify.controllermanager.ControllerManager;
import dev.isxander.controlify.controllermanager.UniqueControllerID;
import dev.isxander.controlify.driver.Driver;
import dev.isxander.controlify.gui.guide.InGameButtonGuide;
import dev.isxander.controlify.ingame.InGameInputHandler;
import dev.isxander.controlify.screenop.ScreenProcessorProvider;
import dev.isxander.controlify.screenop.keyboard.KeyboardOverlayManager;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.virtualmouse.VirtualMouseHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default implementation of {@link ControlifyMultiplayerApi}, backed by {@link Controlify}.
 */
public final class ControlifyMultiplayerImpl implements ControlifyMultiplayerApi {
    private final Controlify controlify;
    private boolean multiplayerMode = false;
    private boolean primaryUsesKeyboardMouse = false;
    private final Map<String, String> claimedControllers = new ConcurrentHashMap<>();
    private final Map<String, ControllerEntity> virtualControllers = new ConcurrentHashMap<>();
    private final Deque<SessionSnapshot> sessionStack = new ArrayDeque<>();

    public ControlifyMultiplayerImpl(Controlify controlify) {
        this.controlify = controlify;
    }

    @Override
    public boolean isMultiplayerMode() {
        return multiplayerMode;
    }

    @Override
    public void setMultiplayerMode(boolean enabled) {
        boolean changed = this.multiplayerMode != enabled;
        this.multiplayerMode = enabled;
        if (enabled) {
            // In managed multiplayer mode, global single-player controller state stays strictly
            // neutral; all controller-bound slots (including Player 1) execute exclusively inside
            // their own pushed ControlifyPlayerSession scopes.
            if (sessionStack.isEmpty()) {
                controlify.setCurrentController(null, false);
            }
        } else if (changed && sessionStack.isEmpty() && controlify.getCurrentController().isEmpty()) {
            // Returning to out-of-world menus (e.g. Title Screen): leave controller selection ready
            // for normal menu navigation on next controller input.
        }
    }

    @Override
    public boolean isPrimaryUsesKeyboardMouse() {
        return primaryUsesKeyboardMouse;
    }

    @Override
    public void setPrimaryUsesKeyboardMouse(boolean kbOnly) {
        this.primaryUsesKeyboardMouse = kbOnly;
        if (multiplayerMode && kbOnly) {
            controlify.setCurrentController(null, false);
        }
    }

    @Override
    public @NotNull List<ControllerEntity> getConnectedControllers() {
        List<ControllerEntity> result = new ArrayList<>();
        controlify.getControllerManager()
                .map(ControllerManager::getConnectedControllers)
                .ifPresent(result::addAll);
        result.addAll(virtualControllers.values());
        return List.copyOf(result);
    }

    @Override
    public @NotNull List<ControllerEntity> getUnclaimedControllers() {
        List<ControllerEntity> all = getConnectedControllers();
        if (all.isEmpty()) return List.of();
        List<ControllerEntity> unclaimed = new ArrayList<>();
        for (ControllerEntity controller : all) {
            if (!claimedControllers.containsKey(controller.uid())) {
                unclaimed.add(controller);
            }
        }
        return unclaimed;
    }

    @Override
    public boolean claimController(@NotNull String controllerUid, @NotNull String ownerId) {
        Objects.requireNonNull(controllerUid, "controllerUid");
        Objects.requireNonNull(ownerId, "ownerId");
        String existing = claimedControllers.putIfAbsent(controllerUid, ownerId);
        boolean claimed = existing == null || existing.equals(ownerId);
        if (claimed && multiplayerMode && !"slot-1".equals(ownerId)) {
            // Prevent the default single-player slot from also driving Player 1 with a secondary player's controller
            // while split-screen is actively running. On the Title Screen (multiplayerMode == false), controllers
            // remain usable for menu navigation.
            controlify.getCurrentController().ifPresent(current -> {
                if (current.uid().equals(controllerUid)) {
                    controlify.setCurrentController(null, false);
                }
            });
        }
        return claimed;
    }

    @Override
    public void releaseController(@NotNull String controllerUid) {
        claimedControllers.remove(controllerUid);
    }

    @Override
    public void releaseAllControllers(@NotNull String ownerId) {
        claimedControllers.entrySet().removeIf(entry -> entry.getValue().equals(ownerId));
    }

    @Override
    public @NotNull Optional<String> getControllerOwner(@NotNull String controllerUid) {
        return Optional.ofNullable(claimedControllers.get(controllerUid));
    }

    @Override
    public boolean isControllerClaimed(@NotNull String controllerUid) {
        return claimedControllers.containsKey(controllerUid);
    }

    @Override
    public @NotNull ControlifyPlayerSession createSession(
            @NotNull String sessionId,
            @Nullable ControllerEntity controller,
            boolean allowKeyboardFallback
    ) {
        return new ControlifyPlayerSession(sessionId, controller, allowKeyboardFallback);
    }

    @Override
    public @NotNull SessionScope pushSession(@Nullable ControlifyPlayerSession session) {
        SessionSnapshot previous = controlify.captureMultiplayerSnapshot();
        sessionStack.push(previous);
        if (session != null) {
            controlify.applyMultiplayerSession(session);
        } else {
            controlify.applyKeyboardMouseSession();
        }
        return () -> {
            if (!sessionStack.isEmpty()) {
                SessionSnapshot restore = sessionStack.pop();
                controlify.restoreMultiplayerSnapshot(restore);
            }
        };
    }

    @Override
    public void tickSession(@NotNull ControlifyPlayerSession session, boolean outOfFocus) {
        try (SessionScope ignored = pushSession(session)) {
            session.controller().ifPresent(controller ->
                    controlify.tickSessionController(controller, outOfFocus));
        }
    }

    @Override
    public void pollFrame() {
        controlify.pollFrame();
    }

    @Override
    public void processSessionLook(@NotNull ControlifyPlayerSession session, float deltaTicks) {
        try (SessionScope ignored = pushSession(session)) {
            session.inGameInputHandler().ifPresent(handler -> handler.processPlayerLook(deltaTicks));
            if (Minecraft.getInstance().screen != null) {
                session.virtualMouseHandler().updateMouse();
            }
        }
    }

    @Override
    public void renderSessionScreenOverlay(
            @NotNull ControlifyPlayerSession session,
            @NotNull GuiGraphics graphics,
            int mouseX,
            int mouseY,
            float partialTick
    ) {
        try (SessionScope ignored = pushSession(session)) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.screen == null) return;
            session.controller().ifPresent(controller -> {
                if (session.keyboardOverlay().isOpenFor(minecraft.screen)) {
                    session.keyboardOverlay().render(graphics, mouseX, mouseY, partialTick);
                    return;
                }
                session.virtualMouseHandler().renderVirtualMouse(graphics);
                ScreenProcessorProvider.provide(minecraft.screen).render(controller, graphics, partialTick);
            });
        }
    }

    @Override
    public void renderSessionHudGuide(
            @NotNull ControlifyPlayerSession session,
            @NotNull GuiGraphics graphics,
            float partialTick
    ) {
        try (SessionScope ignored = pushSession(session)) {
            session.inGameButtonGuide().ifPresent(guide -> guide.renderHud(graphics, partialTick));
        }
    }

    @Override
    public boolean isDropInButtonJustPressed(@NotNull ControllerEntity controller) {
        return ControlifyBindings.PAUSE.on(controller).justPressed();
    }

    @Override
    public boolean isKeyboardFallbackAllowed() {
        return controlify.isActiveKeyboardFallbackAllowed();
    }

    @Override
    public @NotNull ControllerEntity registerVirtualController(@NotNull String uid, @NotNull String displayName) {
        Objects.requireNonNull(uid, "uid");
        Objects.requireNonNull(displayName, "displayName");
        ControllerEntity existing = virtualControllers.get(uid);
        if (existing != null) {
            return existing;
        }

        UniqueControllerID ucid = new VirtualControllerId(uid);
        ControllerType type = new ControllerType(displayName, "default", CUtil.rl("default"), false, false);
        ControllerInfo info = new ControllerInfo(ucid, type, Optional.empty());
        Driver virtualDriver = new Driver() {
            @Override
            public void addComponents(ControllerEntity controller) {
                controller.setComponent(new UIDComponent(uid));
                controller.setComponent(new GUIDComponent("virtual-" + uid));
                controller.setComponent(new DriverNameComponent(displayName));
                controller.setComponent(new InputComponent(
                        controller,
                        15,
                        10,
                        0,
                        true,
                        Set.of(
                                new DeadzoneGroup(CUtil.rl("left_stick"), List.of(
                                        GamepadInputs.LEFT_STICK_AXIS_UP,
                                        GamepadInputs.LEFT_STICK_AXIS_DOWN,
                                        GamepadInputs.LEFT_STICK_AXIS_LEFT,
                                        GamepadInputs.LEFT_STICK_AXIS_RIGHT
                                )),
                                new DeadzoneGroup(CUtil.rl("right_stick"), List.of(
                                        GamepadInputs.RIGHT_STICK_AXIS_UP,
                                        GamepadInputs.RIGHT_STICK_AXIS_DOWN,
                                        GamepadInputs.RIGHT_STICK_AXIS_LEFT,
                                        GamepadInputs.RIGHT_STICK_AXIS_RIGHT
                                ))
                        ),
                        "default"
                ));
            }
        };

        ControllerEntity entity = new ControllerEntity(
                info,
                virtualDriver,
                controlify.config().getSettings().getOrCreateProfileSettings(type.namespace()),
                ProfileSettings.createDefault(type.namespace()),
                CUtil.LOGGER.createSubLogger("VirtualController-" + uid)
        );
        virtualControllers.put(uid, entity);
        return entity;
    }

    @Override
    public void pushVirtualControllerState(
            @NotNull String uid,
            @NotNull Set<String> pressedButtonNames,
            @NotNull Map<String, Float> axisValues
    ) {
        ControllerEntity entity = virtualControllers.get(uid);
        if (entity == null) return;
        entity.input().ifPresent(input -> input.pushState(buildVirtualState(pressedButtonNames, axisValues)));
    }

    @Override
    public void pushVirtualControllerFrameState(
            @NotNull String uid,
            @NotNull Set<String> pressedButtonNames,
            @NotNull Map<String, Float> axisValues
    ) {
        ControllerEntity entity = virtualControllers.get(uid);
        if (entity == null) return;
        entity.input().ifPresent(input -> input.pushFrameState(buildVirtualState(pressedButtonNames, axisValues)));
    }

    private static ControllerStateImpl buildVirtualState(Set<String> pressedButtonNames, Map<String, Float> axisValues) {
        ControllerStateImpl state = new ControllerStateImpl();
        for (String button : pressedButtonNames) {
            state.setButton(CUtil.rl("button/" + button), true);
        }
        for (Map.Entry<String, Float> entry : axisValues.entrySet()) {
            state.setAxis(CUtil.rl("axis/" + entry.getKey()), entry.getValue());
        }
        return state;
    }

    @Override
    public void unregisterVirtualController(@NotNull String uid) {
        virtualControllers.remove(uid);
        releaseController(uid);
    }

    private record VirtualControllerId(String uid) implements UniqueControllerID {
        @Override
        public String toString() {
            return "VIRTUAL-" + uid;
        }
    }

    public record SessionSnapshot(
            @Nullable ControllerEntity currentController,
            @NotNull InputMode currentInputMode,
            @Nullable InGameInputHandler inGameInputHandler,
            @Nullable InGameButtonGuide inGameButtonGuide,
            @NotNull VirtualMouseHandler virtualMouseHandler,
            @NotNull KeyboardOverlayManager keyboardOverlay,
            boolean allowKeyboardFallback
    ) {}
}
