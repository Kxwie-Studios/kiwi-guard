package dev.kxwie.studios.kiwiguard;

import dev.kxwie.studios.kiwiguard.transform.TransformerOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.*;

class SnakeGameExecutionTest {

    private static Map<String, String> snakeSources() {
        var sources = new LinkedHashMap<String, String>();

        sources.put("game.snake.Point", """
                package game.snake;
                public record Point(int x, int y) {
                    public Point step(Direction dir) {
                        return switch (dir) {
                            case UP -> new Point(x, y - 1);
                            case DOWN -> new Point(x, y + 1);
                            case LEFT -> new Point(x - 1, y);
                            case RIGHT -> new Point(x + 1, y);
                        };
                    }
                }
                """);

        sources.put("game.snake.Direction", """
                package game.snake;
                public enum Direction {
                    UP, DOWN, LEFT, RIGHT;

                    public boolean isOpposite(Direction other) {
                        return switch (this) {
                            case UP -> other == DOWN;
                            case DOWN -> other == UP;
                            case LEFT -> other == RIGHT;
                            case RIGHT -> other == LEFT;
                        };
                    }
                }
                """);

        sources.put("game.snake.TickListener", """
                package game.snake;
                public interface TickListener {
                    void onTick(int tick, int score, boolean alive);
                }
                """);

        sources.put("game.snake.SnakeEngine", """
                package game.snake;

                import java.awt.Color;
                import java.awt.Graphics2D;
                import java.awt.event.KeyAdapter;
                import java.awt.event.KeyEvent;
                import java.awt.image.BufferedImage;
                import java.util.ArrayDeque;
                import java.util.ArrayList;
                import java.util.Deque;
                import java.util.List;

                public class SnakeEngine {
                    private final int width;
                    private final int height;
                    private final Deque<Point> body = new ArrayDeque<>();
                    private final List<TickListener> listeners = new ArrayList<>();
                    private Direction direction = Direction.RIGHT;
                    private Point food;
                    private int score = 0;
                    private int ticks = 0;
                    private long seed = 0x5DEECE66DL;
                    private double speedMultiplier = 1.0;
                    private boolean alive = true;

                    public SnakeEngine(int width, int height) {
                        this.width = width;
                        this.height = height;
                        body.addFirst(new Point(width / 2, height / 2));
                        body.addLast(new Point(width / 2 - 1, height / 2));
                        body.addLast(new Point(width / 2 - 2, height / 2));
                        this.food = new Point(width / 2 + 2, height / 2);
                    }

                    private int nextRand(int bound) {
                        seed = (seed * 6364136223846793005L + 1442695040888963407L);
                        int mixed = (int) ((seed >>> 24) ^ (seed & 0xFFFFL));
                        int positive = mixed & 0x7FFFFFFF;
                        return positive % bound;
                    }

                    public synchronized void setDirection(Direction next) {
                        if (next != null && !direction.isOpposite(next)) {
                            direction = next;
                        }
                    }

                    public void addListener(TickListener listener) {
                        listeners.add(listener);
                    }

                    public synchronized boolean tick() {
                        if (!alive) {
                            return false;
                        }
                        ticks++;
                        try {
                            Point next = body.peekFirst().step(direction);
                            if (next.x() < 0 || next.y() < 0 || next.x() >= width || next.y() >= height) {
                                alive = false;
                                return false;
                            }
                            boolean ate = next.equals(food);
                            if (!ate) {
                                body.removeLast();
                            }
                            if (body.contains(next)) {
                                alive = false;
                                return false;
                            }
                            body.addFirst(next);
                            if (ate) {
                                score += 10 + (body.size() * 2);
                                speedMultiplier = Math.min(3.5, speedMultiplier + 0.125);
                                respawnFood();
                            }
                            return true;
                        } finally {
                            for (var listener : listeners) {
                                listener.onTick(ticks, score, alive);
                            }
                        }
                    }

                    private void respawnFood() {
                        for (int attempt = 0; attempt < 32; attempt++) {
                            Point candidate = new Point(nextRand(width), nextRand(height));
                            if (!body.contains(candidate)) {
                                food = candidate;
                                return;
                            }
                        }
                        food = new Point(0, 0);
                    }

                    public int renderFrameHash() {
                        BufferedImage img = new BufferedImage(width * 4, height * 4, BufferedImage.TYPE_INT_RGB);
                        Graphics2D g = img.createGraphics();
                        try {
                            g.setColor(Color.BLACK);
                            g.fillRect(0, 0, img.getWidth(), img.getHeight());
                            g.setColor(Color.GREEN);
                            for (Point p : body) {
                                g.fillRect(p.x() * 4, p.y() * 4, 4, 4);
                            }
                            g.setColor(Color.RED);
                            g.fillRect(food.x() * 4, food.y() * 4, 4, 4);
                        } finally {
                            g.dispose();
                        }
                        int hash = 17;
                        for (int y = 0; y < img.getHeight(); y += 4) {
                            for (int x = 0; x < img.getWidth(); x += 4) {
                                hash = (hash * 31) ^ img.getRGB(x, y);
                            }
                        }
                        return hash;
                    }

                    public KeyAdapter createKeyAdapter() {
                        return new KeyAdapter() {
                            @Override
                            public void keyPressed(KeyEvent e) {
                                switch (e.getKeyCode()) {
                                    case KeyEvent.VK_UP -> setDirection(Direction.UP);
                                    case KeyEvent.VK_DOWN -> setDirection(Direction.DOWN);
                                    case KeyEvent.VK_LEFT -> setDirection(Direction.LEFT);
                                    case KeyEvent.VK_RIGHT -> setDirection(Direction.RIGHT);
                                    default -> {}
                                }
                            }
                        };
                    }

                    public String statusSummary() {
                        return "ticks=" + ticks
                                + "|score=" + score
                                + "|len=" + body.size()
                                + "|alive=" + alive
                                + "|dir=" + Direction.valueOf(direction.name())
                                + "|speed=" + String.format(java.util.Locale.ROOT, "%.3f", speedMultiplier)
                                + "|frame=" + renderFrameHash();
                    }
                }
                """);

        sources.put("game.snake.SnakeMain", """
                package game.snake;

                public class SnakeMain {
                    public static String lastResult = "";

                    public static void main(String[] args) {
                        lastResult = runSimulation();
                    }

                    public static String runSimulation() {
                        SnakeEngine engine = new SnakeEngine(16, 16);
                        final int[] callbackEvents = {0};
                        engine.addListener((tick, score, alive) -> callbackEvents[0] += (alive ? 1 : 100));
                        var adapter = engine.createKeyAdapter();
                        if (adapter == null) {
                            throw new IllegalStateException("KeyAdapter missing");
                        }

                        Direction[] script = {
                                Direction.RIGHT, Direction.RIGHT, Direction.RIGHT,
                                Direction.DOWN, Direction.DOWN, Direction.LEFT,
                                Direction.LEFT, Direction.UP, Direction.RIGHT,
                                Direction.DOWN, Direction.DOWN, Direction.RIGHT
                        };

                        for (int step = 0; step < 60; step++) {
                            if (step < script.length) {
                                engine.setDirection(script[step]);
                            }
                            if (!engine.tick()) {
                                break;
                            }
                        }

                        return engine.statusSummary() + "|events=" + callbackEvents[0];
                    }
                }
                """);

        return sources;
    }

    @Test
    void fullPipelineObfuscatesAndRunsSnakeGameJarIdentically(@TempDir Path tempDir) throws Exception {
        byte[] manifestBytes = "Manifest-Version: 1.0\r\nMain-Class: game.snake.SnakeMain\r\n\r\n"
                .getBytes(StandardCharsets.UTF_8);

        Path inputJar = ObfuscatorTestHarness.compileToJar(
                tempDir,
                "snake.jar",
                snakeSources(),
                Map.of("META-INF/MANIFEST.MF", manifestBytes)
        );

        String expectedResult = runMainAndReadLastResult(inputJar);
        assertTrue(expectedResult.contains("score="), "Unexpected baseline output: " + expectedResult);

        Path outputJar = tempDir.resolve("snake-obf.jar");
        var ctx = ObfuscatorTestHarness.obfuscate(
                inputJar,
                outputJar,
                true,
                true,
                TransformerOrder.createTransformers().toArray(new dev.kxwie.studios.kiwiguard.transform.Transformer[0])
        );

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);

        var entries = ObfuscatorTestHarness.readJarEntries(outputJar);
        assertTrue(entries.containsKey("META-INF/MANIFEST.MF"));
        var outManifest = new Manifest(new ByteArrayInputStream(entries.get("META-INF/MANIFEST.MF")));
        String remappedMain = outManifest.getMainAttributes().getValue("Main-Class");
        assertNotNull(remappedMain);
        assertNotEquals("game.snake.SnakeMain", remappedMain, "Main-Class should be obfuscated and remapped in MANIFEST.MF");

        String obfuscatedResult = runMainAndReadLastResult(outputJar);
        assertEquals(expectedResult, obfuscatedResult,
                "Obfuscated Snake JAR must produce bit-identical simulation & render hash");
        assertTrue(ctx.transformers().size() >= 21);
    }

    private static String runMainAndReadLastResult(Path jarPath) throws Exception {
        var entries = ObfuscatorTestHarness.readJarEntries(jarPath);
        var manifest = new Manifest(new ByteArrayInputStream(entries.get("META-INF/MANIFEST.MF")));
        String mainClassName = manifest.getMainAttributes().getValue("Main-Class");

        try (var loader = new URLClassLoader(new URL[]{jarPath.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var mainClass = Class.forName(mainClassName, true, loader);
            var mainMethod = mainClass.getDeclaredMethod("main", String[].class);
            mainMethod.invoke(null, (Object) new String[0]);

            for (var field : mainClass.getDeclaredFields()) {
                if (field.getType() == String.class) {
                    field.setAccessible(true);
                    Object val = field.get(null);
                    if (val instanceof String s && s.startsWith("ticks=")) {
                        return s;
                    }
                }
            }
            fail("Could not locate populated Snake simulation result on " + mainClassName);
            return "";
        }
    }
}
