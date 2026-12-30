package cr.chromapie.neikit;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.config.Configuration;

/** Keep file I/O off both game threads. Only bounded, already formatted strings enter the queue. */
public final class Diagnostics {
    static final String CATEGORY = "diagnostics";
    private static final String KEY = "neikit.config." + CATEGORY;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final ThreadPoolExecutor WRITER = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), task -> {
                Thread thread = new Thread(task, "NEI Kit diagnostics");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardPolicy());
    private static Path directory;
    private static String side;
    private static volatile LogFile active;

    private Diagnostics() {}

    static void initialize(File config, String physicalSide) {
        directory = config.getAbsoluteFile().getParentFile().toPath().resolve("logs");
        side = physicalSide;
    }

    static void configure(Configuration config) {
        config.getCategory(CATEGORY).setLanguageKey(KEY)
                .setPropertyOrder(Arrays.asList("enabled", "detailed", "fileSizeMiB"));
        boolean enabled = config.getBoolean("enabled", CATEGORY, true, "Write a local NEI Kit log.", KEY + ".enabled");
        boolean detailed = config.getBoolean("detailed", CATEGORY, false,
                "Include recipe identifiers, input counts and shortages.", KEY + ".detailed");
        int size = config.getInt("fileSizeMiB", CATEGORY, 2, 1, 16,
                "Size per log in MiB. Retain the current file and one previous file.", KEY + ".fileSizeMiB");
        if (!enabled || directory == null) {
            active = null;
            return;
        }
        int limit = size * 1024 * 1024;
        LogFile file = active;
        if (file != null && file.limit == limit && file.detailed == detailed) return;
        active = new LogFile(directory, limit, detailed);
        info("NEI Kit " + Tags.VERSION + " side=" + side + " detailed=" + detailed + " limitMiB=" + size);
    }

    public static boolean detailed() {
        LogFile file = active;
        return file != null && file.detailed;
    }

    // Never serialize player names, display names, addresses or NBT to diagnostics.
    public static String item(ItemStack stack) {
        return stack == null ? "-" : Item.itemRegistry.getNameForObject(stack.getItem()) + "@" + stack.getItemDamage();
    }

    public static void info(String message) {
        write("INFO", message);
    }

    public static void detail(String message) {
        if (detailed()) write("DEBUG", message);
    }

    public static void failure(String event, Throwable error) {
        StackTraceElement[] trace = error.getStackTrace();
        write("WARN", event + " " + error.getClass().getName() + (trace.length > 0 ? " at " + trace[0] : ""));
    }

    private static void write(String level, String message) {
        LogFile file = active;
        if (file == null) return;
        String text = message.length() > 2048 ? message.substring(0, 2045) + "..." : message;
        String line = TIME.format(LocalDateTime.now()) + " [" + level + "] " + text.replace('\r', ' ').replace('\n', ' ');
        WRITER.execute(() -> {
            if (active != file) return;
            try {
                file.append(line);
            } catch (IOException | RuntimeException unavailable) {
                if (active == file) active = null;
                NeiKit.LOG.warn("Disabling NEI Kit file logging after a write failure", unavailable);
            }
        });
    }

    static final class LogFile {
        private final Path current;
        private final Path previous;
        private final int limit;
        private final boolean detailed;
        private boolean initialized;

        LogFile(Path directory, int limit, boolean detailed) {
            this.current = directory.resolve("neikit.log");
            this.previous = directory.resolve("neikit.1.log");
            this.limit = limit;
            this.detailed = detailed;
        }

        void append(String line) throws IOException {
            byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (bytes.length > limit) return;
            if (!initialized) {
                Files.createDirectories(current.getParent());
                // A newly reduced limit applies to existing logs as well.
                if (Files.exists(previous) && Files.size(previous) > limit) Files.delete(previous);
                if (Files.exists(current) && Files.size(current) > limit) Files.delete(current);
                initialized = true;
            }
            if (Files.exists(current) && Files.size(current) > limit - bytes.length) {
                Files.move(current, previous, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.write(current, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
    }
}
