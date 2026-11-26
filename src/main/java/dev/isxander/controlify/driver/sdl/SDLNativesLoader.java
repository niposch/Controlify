package dev.isxander.controlify.driver.sdl;

import com.sun.jna.Platform;
import dev.isxander.controlify.debug.DebugProperties;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.utils.log.ControlifyLogger;
import dev.isxander.sdl3java.jna.SdlNativeLibraryLoader;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

public final class SDLNativesLoader {
    private static final ControlifyLogger logger = CUtil.LOGGER.createSubLogger("SDLNativesLoader");

    private static boolean hasAttemptedLoad = false;
    private static @Nullable LoadedSDLNatives loadedSDLNatives;

    public static Optional<LoadedSDLNatives> get() {
        return Optional.ofNullable(loadedSDLNatives);
    }

    public static boolean hasAttemptedLoad() {
        return hasAttemptedLoad;
    }

    public static boolean isLoaded() {
        return loadedSDLNatives != null;
    }

    public static Optional<LoadedSDLNatives> getOrLoad() {
        tryLoad();
        return get();
    }

    /**
     * @return true if SDL successfully loaded, false otherwise
     */
    public static boolean tryLoad() {
        if (hasAttemptedLoad) {
            return isLoaded();
        }

        hasAttemptedLoad = true;

        try {
            String path = null;
            if (CUtil.IS_POJAV_LAUNCHER) {
                logger.log("Detected PojavLauncher.");
                String nativesFolderName = System.getenv("POJAV_NATIVEDIR");
                Path libsLocation = Path.of(nativesFolderName).toAbsolutePath();
                path = libsLocation.resolve("libSDL3.so").toString();
            }
            if (DebugProperties.SDL_NATIVES_OVERRIDE != null) {
                path = DebugProperties.SDL_NATIVES_OVERRIDE;
                logger.log("Using SDL natives override path: {}", path);
            }
            if (path == null) {
                // Always prefer Controlify's bundled SDL3 native library by extracting it to a temp file
                // so JNA cannot accidentally pick up an older system or third-party SDL3 DLL on PATH.
                Path extracted = extractBundledSdl();
                if (extracted != null) {
                    path = extracted.toAbsolutePath().toString();
                } else {
                    path = SdlNativeLibraryLoader.SDL_LIBRARY_NAME;
                }
            }

            logger.log("Attempting to load SDL3 from {}", path);

            SdlNativeLibraryLoader.loadLibSDL3FromFilePathNow(path);
            SDL3Extra.setLoadedLibraryPath(path);

            loadedSDLNatives = new LoadedSDLNatives();
            loadedSDLNatives.startSDL3();
            logger.log("Successfully loaded SDL3 natives");

            return true;
        } catch (UnsatisfiedLinkError e) {
            logger.error("Failed to find SDL. Need {}", e, Platform.RESOURCE_PREFIX);
        } catch (Throwable e) {
            logger.error("Failed to load SDL natives", e);
        }

        return false;
    }

    private static @Nullable Path extractBundledSdl() {
        String libFileName = System.mapLibraryName("SDL3");
        String resourcePath = Platform.RESOURCE_PREFIX + "/" + libFileName;
        try (InputStream is = SDLNativesLoader.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (is == null) {
                logger.warn("Bundled SDL3 resource not found at {}, falling back to default JNA search", resourcePath);
                return null;
            }
            int dot = libFileName.lastIndexOf('.');
            String prefix = dot > 0 ? libFileName.substring(0, dot) + "-" : libFileName + "-";
            String suffix = dot > 0 ? libFileName.substring(dot) : ".tmp";
            Path tempFile = Files.createTempFile("controlify-sdl3-" + prefix, suffix);
            Files.copy(is, tempFile, StandardCopyOption.REPLACE_EXISTING);
            tempFile.toFile().deleteOnExit();
            logger.debugLog("Extracted bundled SDL3 ({}) to {}", resourcePath, tempFile);
            return tempFile;
        } catch (IOException e) {
            logger.error("Failed to extract bundled SDL3 native from {}", resourcePath, e);
            return null;
        }
    }
}
