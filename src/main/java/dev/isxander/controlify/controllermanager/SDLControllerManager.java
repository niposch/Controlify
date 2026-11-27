package dev.isxander.controlify.controllermanager;

import com.google.common.io.ByteStreams;
import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.config.settings.profile.ProfileSettings;
import dev.isxander.controlify.controller.info.ControllerInfo;
import dev.isxander.controlify.controller.id.ControllerType;
import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.debug.DebugProperties;
import dev.isxander.controlify.driver.CompoundDriver;
import dev.isxander.controlify.driver.Driver;
import dev.isxander.controlify.driver.sdl.DecodedGUID;
import dev.isxander.controlify.driver.sdl.SDL3Extra;
import dev.isxander.controlify.driver.sdl.SDL3GamepadDriver;
import dev.isxander.controlify.driver.sdl.SDL3JoystickDriver;
import dev.isxander.controlify.driver.sdl.SDLNativesLoader;
import dev.isxander.controlify.driver.sdl.SDLUtil;
import dev.isxander.controlify.driver.steamdeck.SteamDeckDriver;
import dev.isxander.controlify.driver.steamdeck.SteamDeckUtil;
import dev.isxander.controlify.driver.xinput.XInputBridgeClient;
import dev.isxander.controlify.driver.xinput.XInputBridgeDriver;
import dev.isxander.controlify.hid.ControllerHIDService;
import dev.isxander.controlify.hid.HIDDevice;
import dev.isxander.controlify.hid.HIDID;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.utils.ControllerUtils;
import dev.isxander.controlify.utils.log.ControlifyLogger;
import dev.isxander.sdl3java.api.events.SDL_EventFilter;
import dev.isxander.sdl3java.api.events.events.SDL_Event;
import dev.isxander.sdl3java.api.gamepad.SDL_Gamepad;
import dev.isxander.sdl3java.api.iostream.SDL_IOStream;
import dev.isxander.sdl3java.api.joystick.SDL_Joystick;
import dev.isxander.sdl3java.api.joystick.SDL_JoystickGUID;
import dev.isxander.sdl3java.api.joystick.SDL_JoystickID;
import dev.isxander.sdl3java.jna.size_t;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.jetbrains.annotations.NotNull;

import java.io.InputStream;
import java.util.*;
import java.util.stream.Collectors;

import static dev.isxander.sdl3java.api.error.SdlError.*;
import static dev.isxander.sdl3java.api.events.SDL_EventType.*;
import static dev.isxander.sdl3java.api.events.SdlEvents.*;
import static dev.isxander.sdl3java.api.gamepad.SdlGamepad.*;
import static dev.isxander.sdl3java.api.iostream.SdlIOStream.*;
import static dev.isxander.sdl3java.api.joystick.SdlJoystick.*;

public class SDLControllerManager extends AbstractControllerManager {

    private SDL_Event event = new SDL_Event();

    // must keep a reference to prevent GC from collecting it and the callback failing
    @SuppressWarnings({"FieldCanBeLocal", "unused"})
    private final EventFilter eventFilter;

    private boolean steamDeckConsumed = false;
    private final Map<String, SDLDeviceMeta> deviceMetaByUid = new HashMap<>();

    private record SDLDeviceMeta(int vid, int pid, boolean nativeHidapi, boolean steamVirtualGamepad) {}

    public SDLControllerManager(ControlifyLogger logger) {
        super(logger);
        logger.debugLog("Controller manager using SDL3");
        logger.validateIsTrue(SDLNativesLoader.isLoaded(), "SDL3 natives must be loaded before creating SDLControllerManager");

        SDL_SetEventFilter(eventFilter = new EventFilter(), Pointer.NULL);
    }

    @Override
    public void tick(boolean outOfFocus) {
        if (event == null) {
            logger.error("SDL_Event has somehow been set to null. Recreating...");
            event = new SDL_Event();
        }

        while (SDL_PollEvent(event)) {
            switch (event.type) {
                // On added, `which` refers to the device index
                case SDL_EVENT_JOYSTICK_ADDED -> {
                    SDL_JoystickID jid = event.jdevice.which;
                    logger.validateIsTrue(jid != null, "event.jdevice.which was null during SDL_EVENT_JOYSTICK_ADDED event");

                    logger.debugLog("SDL event: Joystick added: {}", jid.intValue());

                    UniqueControllerID ucid = new SDLUniqueControllerID(jid);

                    Optional<ControllerEntity> controllerOpt = tryCreate(
                            ucid,
                            fetchTypeFromSDL(jid)
                                    .orElse(new ControllerHIDService.ControllerHIDInfo(ControllerType.DEFAULT, Optional.empty()))
                    );
                    controllerOpt.ifPresent(controller -> {
                        ControllerUtils.wrapControllerError(() -> onControllerConnected(controller, true), "Connecting controller", controller);
                    });
                }

                // On removed, `which` refers to the device instance ID
                case SDL_EVENT_JOYSTICK_REMOVED -> {
                    SDL_JoystickID jid = event.jdevice.which;
                    logger.validateIsTrue(jid != null, "event.jdevice.which was null during SDL_EVENT_JOYSTICK_REMOVED event");

                    logger.debugLog("SDL event: Joystick removed: {}", jid.intValue());

                    getController(new SDLUniqueControllerID(jid))
                            .ifPresentOrElse(
                                    this::onControllerRemoved,
                                    () -> CUtil.LOGGER.warn("Controller removed but not found: {}", jid.intValue())
                            );
                }
            }
        }

        syncXInputBridgeControllers(true);

        super.tick(outOfFocus);
    }

    @Override
    public void pollFrame(boolean outOfFocus) {
        if (!outOfFocus) {
            SDL_UpdateGamepads();
        }
        super.pollFrame(outOfFocus);
    }

    @Override
    public void discoverControllers() {
        logger.debugLog("Discovering controllers...");

        SDL_JoystickID[] joysticks = SDL_GetJoysticks();
        for (SDL_JoystickID jid : joysticks) {
            Optional<ControllerEntity> controllerOpt = tryCreate(
                    new SDLUniqueControllerID(jid),
                    fetchTypeFromSDL(jid)
                            .orElse(new ControllerHIDService.ControllerHIDInfo(ControllerType.DEFAULT, Optional.empty()))
            );
            controllerOpt.ifPresent(controller -> onControllerConnected(controller, false));
        }

        syncXInputBridgeControllers(false);
    }

    private void syncXInputBridgeControllers(boolean hotplug) {
        if (!XInputBridgeClient.isRunning()) {
            return;
        }
        ControllerType xboxType = new ControllerType("Xbox Controller", "default", CUtil.rl("xbox_one"), false, false);
        for (int slot = 0; slot < XInputBridgeClient.MAX_SLOTS; slot++) {
            XInputBridgeUniqueControllerID ucid = new XInputBridgeUniqueControllerID(slot);
            boolean shouldExpose = XInputBridgeClient.shouldExposeBridgedSlot(slot);
            ControllerEntity existing = controllersByJid.get(ucid);

            if (shouldExpose && existing == null) {
                Optional<ControllerEntity> created = tryCreate(
                        ucid,
                        new ControllerHIDService.ControllerHIDInfo(xboxType, Optional.empty())
                );
                created.ifPresent(controller -> {
                    if (hotplug) {
                        ControllerUtils.wrapControllerError(() -> onControllerConnected(controller, true), "Connecting XInput bridged controller", controller);
                    } else {
                        onControllerConnected(controller, false);
                    }
                });
            } else if (!shouldExpose && existing != null) {
                onControllerRemoved(existing);
            }
        }
    }

    @Override
    protected Optional<ControllerEntity> createController(UniqueControllerID ucid, ControllerHIDService.ControllerHIDInfo hidInfo, ControlifyLogger controllerLogger) {
        if (ucid instanceof XInputBridgeUniqueControllerID bridged) {
            controllerLogger.debugLog("Creating XInput bridged controller for slot {}", bridged.slot());
            List<Driver> drivers = List.of(new XInputBridgeDriver(bridged.slot()));
            CompoundDriver compoundDriver = new CompoundDriver(drivers);
            ControllerInfo info = new ControllerInfo(ucid, hidInfo.type(), hidInfo.hidDevice());
            ControllerEntity controller = new ControllerEntity(
                    info,
                    compoundDriver,
                    this.controlify.config().getSettings().getOrCreateProfileSettings(info.type().namespace()),
                    ProfileSettings.createDefault(info.type().namespace()),
                    controllerLogger
            );
            this.addController(ucid, controller);
            return Optional.of(controller);
        }

        SDL_JoystickID jid = ((SDLUniqueControllerID) ucid).jid();
        controllerLogger.debugLog("Creating controller: {}", jid.intValue());

        boolean isGamepad = isControllerGamepad(ucid) && !DebugProperties.FORCE_JOYSTICK;
        controllerLogger.debugLog("Controller is gamepad: {}", isGamepad);

        int vid = SDL_GetJoystickVendorForID(jid) & 0xFFFF;
        int pid = SDL_GetJoystickProductForID(jid) & 0xFFFF;
        DecodedGUID decodedGuid = DecodedGUID.fromGUID(SDL_GetJoystickGUIDForID(jid));
        boolean nativeHidapi = decodedGuid.driverSignature() != null && decodedGuid.driverSignature() == (byte) 'h';
        boolean steamVirtualGamepad = (vid == 0x28DE && pid == 0x11FF);

        List<Driver> drivers = new ArrayList<>();
        if ((SteamDeckUtil.DECK_MODE.isGamingMode() || DebugProperties.STEAM_DECK_CUSTOM_CEF_URL != null)
            && !steamDeckConsumed
            && hidInfo.type().namespace().equals(SteamDeckUtil.STEAM_DECK_NAMESPACE)
        ) {
            controllerLogger.debugLog("Controller is steam deck candidate");
            Optional<SteamDeckDriver> steamDeckDriver = SteamDeckDriver.create(controllerLogger);
            if (steamDeckDriver.isPresent()) {
                drivers.add(steamDeckDriver.get());
                steamDeckConsumed = true;
                controllerLogger.debugLog("Adding SteamDeckDriver - this controller has been reserved for Steam Deck");
            }
        }

        SDL_Gamepad openedGamepad = null;
        SDL_Joystick openedJoystick = null;
        if (isGamepad) {
            openedGamepad = SDLUtil.openGamepad(jid);
            long steamHandle = SDL3Extra.SDL_GetGamepadSteamHandle(openedGamepad);
            if (steamHandle != 0L) {
                steamVirtualGamepad = true;
                controllerLogger.debugLog("Controller is a Steam Virtual Gamepad (steamHandle=0x{})", Long.toHexString(steamHandle));
            }
        } else {
            openedJoystick = SDLUtil.openJoystick(jid);
        }

        // Deduplicate Steam Virtual Gamepads when the same physical controller is already open
        // natively via HIDAPI (e.g. Steam Controller 2026 launched through Steam with Steam Input
        // active), while keeping Steam Virtual Gamepads for controllers without a native HIDAPI
        // counterpart (e.g. Xbox 360 / XInput controllers wrapped by Steam Input).
        if (steamVirtualGamepad && shouldSuppressSteamVirtualDuplicate(vid, pid)) {
            controllerLogger.log(
                    "Skipping redundant Steam Virtual Gamepad #{} (VID=0x{}, PID=0x{}) because native HIDAPI device is already active",
                    jid.intValue(), Integer.toHexString(vid), Integer.toHexString(pid)
            );
            if (openedGamepad != null) SDL_CloseGamepad(openedGamepad);
            if (openedJoystick != null) SDL_CloseJoystick(openedJoystick);
            return Optional.empty();
        }
        if (nativeHidapi) {
            removeSupersededSteamVirtualGamepad(vid, pid, controllerLogger);
        }

        if (openedGamepad != null) {
            drivers.add(new SDL3GamepadDriver(openedGamepad, jid, hidInfo.type(), controllerLogger));
        } else {
            drivers.add(new SDL3JoystickDriver(openedJoystick, jid, hidInfo.type(), controllerLogger));
        }

        controllerLogger.debugLog("Drivers: {}", drivers.stream().map(driver -> driver.getClass().getSimpleName()).collect(Collectors.joining(", ")));

        CompoundDriver compoundDriver = new CompoundDriver(drivers);

        ControllerInfo info = new ControllerInfo(ucid, hidInfo.type(), hidInfo.hidDevice());
        ControllerEntity controller = new ControllerEntity(
                info,
                compoundDriver,
                this.controlify.config().getSettings().getOrCreateProfileSettings(info.type().namespace()),
                ProfileSettings.createDefault(info.type().namespace()),
                controllerLogger
        );

        controllerLogger.debugLog("Unique Controller ID: {}", info.ucid());

        this.addController(ucid, controller);
        this.deviceMetaByUid.put(controller.uid(), new SDLDeviceMeta(vid, pid, nativeHidapi, steamVirtualGamepad));
        return Optional.of(controller);
    }

    @Override
    public void closeController(String uid) {
        this.deviceMetaByUid.remove(uid);
        super.closeController(uid);
    }

    private boolean shouldSuppressSteamVirtualDuplicate(int vid, int pid) {
        if (vid == 0) return false;
        long matchingNativeHidapi = 0;
        long matchingSteamVirtual = 0;
        for (SDLDeviceMeta meta : deviceMetaByUid.values()) {
            if (!samePhysicalControllerFamily(meta.vid(), meta.pid(), vid, pid)) continue;
            if (meta.nativeHidapi()) matchingNativeHidapi++;
            if (meta.steamVirtualGamepad()) matchingSteamVirtual++;
        }
        return matchingNativeHidapi > matchingSteamVirtual;
    }

    private void removeSupersededSteamVirtualGamepad(int vid, int pid, ControlifyLogger controllerLogger) {
        if (vid == 0) return;
        ControllerEntity toRemove = null;
        for (Map.Entry<String, SDLDeviceMeta> entry : deviceMetaByUid.entrySet()) {
            SDLDeviceMeta meta = entry.getValue();
            if (meta.steamVirtualGamepad() && samePhysicalControllerFamily(meta.vid(), meta.pid(), vid, pid)) {
                toRemove = controllersByUid.get(entry.getKey());
                if (toRemove != null) break;
            }
        }
        if (toRemove != null) {
            controllerLogger.log(
                    "Replacing Steam Virtual Gamepad '{}' with native HIDAPI controller (VID=0x{}, PID=0x{})",
                    toRemove.name(), Integer.toHexString(vid), Integer.toHexString(pid)
            );
            onControllerRemoved(toRemove);
        }
    }

    private static boolean samePhysicalControllerFamily(int vidA, int pidA, int vidB, int pidB) {
        if (vidA == 0 || vidB == 0 || vidA != vidB) return false;
        if (pidA != 0 && pidA == pidB) return true;
        if (vidA == 0x28DE) {
            // Steam's virtualgamepadinfo.txt reports Triton as 0x1302 (USB) even when the
            // native HIDAPI dongle exposes 0x1304 (or 0x1303/0x1305); treat them as one family.
            if (isSteamTritonPid(pidA) && isSteamTritonPid(pidB)) return true;
            if (isSteamControllerV1Pid(pidA) && isSteamControllerV1Pid(pidB)) return true;
        }
        return false;
    }

    private static boolean isSteamTritonPid(int pid) {
        return pid == 0x1302 || pid == 0x1303 || pid == 0x1304 || pid == 0x1305;
    }

    private static boolean isSteamControllerV1Pid(int pid) {
        return pid == 0x1102 || pid == 0x1142;
    }

    @Override
    public boolean probeConnectedControllers() {
        if (SDL_HasJoystick() || SDL_HasGamepad()) {
            return true;
        }
        if (XInputBridgeClient.isRunning()) {
            for (int slot = 0; slot < XInputBridgeClient.MAX_SLOTS; slot++) {
                if (XInputBridgeClient.shouldExposeBridgedSlot(slot)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean isControllerGamepad(UniqueControllerID ucid) {
        if (ucid instanceof XInputBridgeUniqueControllerID) {
            return true;
        }
        SDL_JoystickID jid = ((SDLUniqueControllerID) ucid).jid;
        return SDL_IsGamepad(jid);
    }

    @Override
    protected String getControllerSystemName(UniqueControllerID ucid) {
        if (ucid instanceof XInputBridgeUniqueControllerID bridged) {
            return "Xbox Controller (XInput #" + (bridged.slot() + 1) + ")";
        }
        SDL_JoystickID jid = ((SDLUniqueControllerID) ucid).jid;
        return isControllerGamepad(ucid) ? SDL_GetGamepadNameForID(jid) : SDL_GetJoystickNameForID(jid);
    }

    @Override
    public void close() {
        XInputBridgeClient.shutdown();
        super.close();
    }

    private Optional<ControllerEntity> getController(UniqueControllerID ucid) {
        return Optional.ofNullable(controllersByJid.getOrDefault(ucid, null));
    }

    @Override
    protected void loadGamepadMappings(ResourceProvider resourceProvider) {
        CUtil.LOGGER.debugLog("Loading gamepad mappings...");

        Optional<Resource> resourceOpt = resourceProvider
                .getResource(CUtil.rl("controllers/gamecontrollerdb-sdl3.txt"));
        if (resourceOpt.isEmpty()) {
            CUtil.LOGGER.error("Failed to find game controller database.");
            return;
        }

        try (InputStream is = resourceOpt.get().open()) {
            byte[] bytes = ByteStreams.toByteArray(is);

            try (Memory memory = new Memory(bytes.length)) {
                memory.write(0, bytes, 0, bytes.length);

                SDL_IOStream stream = SDL_IOFromConstMem(memory, new size_t(bytes.length));
                if (stream == null) throw new IllegalStateException("Failed to open stream");

                int count = SDL_AddGamepadMappingsFromIO(stream, true);
                if (count < 0) {
                    CUtil.LOGGER.error("Failed to load gamepad mappings: {}", SDL_GetError());
                } else if (count == 0) {
                    CUtil.LOGGER.warn("Successfully applied gamepad mappings but none were found for this OS. Unsupported OS?");
                } else {
                    CUtil.LOGGER.log("Successfully loaded {} gamepad mapping entries!", count);
                }
            }
        } catch (Throwable e) {
            CUtil.LOGGER.error("Failed to load gamepad mappings", e);
        }
    }

    private static Optional<ControllerHIDService.ControllerHIDInfo> fetchTypeFromSDL(SDL_JoystickID jid) {
        int vid = SDL_GetJoystickVendorForID(jid);
        int pid = SDL_GetJoystickProductForID(jid);
        SDL_JoystickGUID guid = SDL_GetJoystickGUIDForID(jid);
        String guidStr = guid.toString();

        if (vid != 0 && pid != 0) {
            CUtil.LOGGER.log("Using SDL to identify controller type.");
            return Optional.of(new ControllerHIDService.ControllerHIDInfo(
                    Controlify.instance().controllerTypeManager().getControllerType(new HIDID(vid, pid)),
                    Optional.of(new HIDDevice.SDLHidApi(vid, pid, guidStr))
            ));
        }

        return Optional.empty();
    }

    public record XInputBridgeUniqueControllerID(int slot) implements UniqueControllerID {
        @Override
        public String toString() {
            return "XINPUT-BRIDGE-" + slot;
        }
    }

    public record SDLUniqueControllerID(@NotNull SDL_JoystickID jid) implements UniqueControllerID {
        @Override
        public boolean equals(Object obj) {
            return obj instanceof SDLUniqueControllerID && ((SDLUniqueControllerID) obj).jid.equals(jid);
        }

        @Override
        public String toString() {
            return "SDL-" + jid.longValue();
        }

        @Override
        public int hashCode() {
            return Objects.hash(jid.longValue());
        }
    }

    private static class EventFilter implements SDL_EventFilter {
        @Override
        public boolean filterEvent(Pointer userdata, SDL_Event event) {
            switch (event.type) {
                case SDL_EVENT_JOYSTICK_ADDED:
                case SDL_EVENT_JOYSTICK_REMOVED:
                    return true;
                default:
                    return false;
            }
        }
    }
}
