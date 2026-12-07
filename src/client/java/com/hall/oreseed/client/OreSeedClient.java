package com.hall.oreseed.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelTerrainRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.IntegratedServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class OreSeedClient implements ClientModInitializer {
    private static OreSeedClient instance;

    private static final double RANGE = 96.0;   // itni door tak ke ores glow honge
    private static final int MAX_BOXES = 1500;  // buffer overflow se bachne ke liye
    // diamond (cyan), emerald (green), gold (yellow), ancient debris (orange)
    private static final float[][] COLORS = {
            {0.1f, 0.9f, 1.0f}, {0.1f, 1.0f, 0.2f}, {1.0f, 0.9f, 0.1f}, {1.0f, 0.5f, 0.1f}
    };

    // --- Render pipeline (Fabric docs 26.3 "Rendering in the World" se) ---
    private static final RenderPipeline FILLED_THROUGH_WALLS = RenderPipelines.register(
            RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
                    .withLocation(Identifier.fromNamespaceAndPath("oreseed", "pipeline/ore_through_walls"))
                    .withDepthStencilState(Optional.empty())
                    .build()
    );
    private static final Vector4f COLOR_MODULATOR = new Vector4f(1f, 1f, 1f, 1f);
    private static final Vector3f MODEL_OFFSET = new Vector3f();
    private static final Matrix4f TEXTURE_MATRIX = new Matrix4f();
    private static final StagedVertexBuffer STAGED_BUFFER =
            new StagedVertexBuffer(() -> "OreSeed Buffer", RenderType.SMALL_BUFFER_SIZE);

    private volatile List<OreState> states = List.of();
    private StagedVertexBuffer.Draw draw;

    private record OreState(int x, int y, int z, float r, float g, float b, float a) {}

    public static OreSeedClient getInstance() {
        return instance;
    }

    @Override
    public void onInitializeClient() {
        instance = this;
        LevelExtractionEvents.END_EXTRACTION.register(this::extract);
        LevelRenderEvents.BEFORE_RENDER_PASS.register(this::prepare);
        LevelRenderEvents.END_MAIN.register(_ -> STAGED_BUFFER.endFrame());
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> registerCommands(dispatcher));
    }

    // ---------------- Commands ----------------
    private void registerCommands(com.mojang.brigadier.CommandDispatcher<FabricClientCommandSource> dispatcher) {
        // /orescan <radius>  -> single player me chalao
        dispatcher.register(ClientCommands.literal("orescan")
                .then(ClientCommands.argument("radius", IntegerArgumentType.integer(1, 32))
                        .executes(ctx -> {
                            Minecraft mc = Minecraft.getInstance();
                            FabricClientCommandSource src = ctx.getSource();
                            IntegratedServer server = mc.getSingleplayerServer();
                            if (server == null || mc.player == null) {
                                src.sendError(Component.literal("Ye command sirf single player me chalta hai."));
                                return 0;
                            }
                            int radius = IntegerArgumentType.getInteger(ctx, "radius");
                            ChunkPos center = mc.player.chunkPosition();
                            src.sendFeedback(Component.literal("Scan shuru... (game thodi der freeze ho sakta hai)"));
                            server.execute(() -> {
                                var level = server.overworld();
                                long seed = level.getSeed();
                                List<int[]> found = OreScanner.scan(level, center, radius);
                                String msg;
                                try {
                                    OreScanner.save(seed, found);
                                    msg = "Scan done: " + found.size() + " ores, seed " + seed + " ke naam se save hue.";
                                } catch (Exception e) {
                                    msg = "Scan done (" + found.size() + " ores) par save fail: " + e.getMessage();
                                }
                                OreScanner.ores = List.copyOf(found);
                                String finalMsg = msg;
                                mc.execute(() -> src.sendFeedback(Component.literal(finalMsg)));
                            });
                            return 1;
                        })));

        // /oreload <seed>  -> multiplayer me chalao
        dispatcher.register(ClientCommands.literal("oreload")
                .then(ClientCommands.argument("seed", LongArgumentType.longArg())
                        .executes(ctx -> {
                            FabricClientCommandSource src = ctx.getSource();
                            long seed = LongArgumentType.getLong(ctx, "seed");
                            try {
                                int n = OreScanner.load(seed);
                                if (n < 0) {
                                    src.sendError(Component.literal("Is seed ki file nahi mili (game folder/oreseed/)."));
                                    return 0;
                                }
                                src.sendFeedback(Component.literal("Loaded " + n + " ores. Glow on."));
                                return 1;
                            } catch (Exception e) {
                                src.sendError(Component.literal("Load fail: " + e.getMessage()));
                                return 0;
                            }
                        })));

        // /oreclear -> glow band
        dispatcher.register(ClientCommands.literal("oreclear").executes(ctx -> {
            OreScanner.ores = List.of();
            ctx.getSource().sendFeedback(Component.literal("Glow off."));
            return 1;
        }));
    }

    // ---------------- Extraction phase ----------------
    private void extract(LevelExtractionContext context) {
        Minecraft mc = Minecraft.getInstance();
        List<int[]> all = OreScanner.ores;
        if (mc.player == null || all.isEmpty()) {
            this.states = List.of();
            return;
        }
        Vec3 p = mc.player.position();
        double max = RANGE * RANGE;
        List<OreState> out = new ArrayList<>();
        for (int[] o : all) {
            double dx = o[0] + 0.5 - p.x, dy = o[1] + 0.5 - p.y, dz = o[2] + 0.5 - p.z;
            if (dx * dx + dy * dy + dz * dz > max) continue;
            float[] c = COLORS[o[3]];
            out.add(new OreState(o[0], o[1], o[2], c[0], c[1], c[2], 0.5f));
            if (out.size() >= MAX_BOXES) break;
        }
        this.states = List.copyOf(out);
    }

    // ---------------- Drawing phase ----------------
    private void prepare(LevelTerrainRenderContext context) {
        List<OreState> list = this.states;
        if (list.isEmpty()) {
            this.draw = null;
            return;
        }

        VertexFormat formatBinding = FILLED_THROUGH_WALLS.getVertexFormatBinding(0);
        assert formatBinding != null;
        PrimitiveTopology primitive = FILLED_THROUGH_WALLS.getPrimitiveTopology();
        StagedVertexBuffer.Draw d = STAGED_BUFFER.appendDraw(formatBinding, primitive,
                primitive == PrimitiveTopology.QUADS ? RenderSystem.getProjectionType().vertexSorting() : null);

        Matrix4f matrix = new Matrix4f();
        Vec3 camera = context.levelState().cameraRenderState.pos;
        matrix.translate((float) -camera.x, (float) -camera.y, (float) -camera.z);
        VertexConsumer builder = STAGED_BUFFER.getVertexBuilder(d);

        for (OreState s : list) {
            renderFilledBox(matrix, builder, s.x(), s.y(), s.z(), s.x() + 1, s.y() + 1, s.z() + 1,
                    s.r(), s.g(), s.b(), s.a());
        }

        STAGED_BUFFER.upload();
        this.draw = d;
    }

    private void renderFilledBox(Matrix4fc m, VertexConsumer buffer, float minX, float minY, float minZ,
                                 float maxX, float maxY, float maxZ, float red, float green, float blue, float alpha) {
        // Front
        buffer.addVertex(m, minX, minY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, minY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, maxY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, minX, maxY, maxZ).setColor(red, green, blue, alpha);
        // Back
        buffer.addVertex(m, maxX, minY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, minX, minY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, minX, maxY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, maxY, minZ).setColor(red, green, blue, alpha);
        // Left
        buffer.addVertex(m, minX, minY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, minX, minY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, minX, maxY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, minX, maxY, minZ).setColor(red, green, blue, alpha);
        // Right
        buffer.addVertex(m, maxX, minY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, minY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, maxY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, maxY, maxZ).setColor(red, green, blue, alpha);
        // Top
        buffer.addVertex(m, minX, maxY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, maxY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, maxY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, minX, maxY, minZ).setColor(red, green, blue, alpha);
        // Bottom
        buffer.addVertex(m, minX, minY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, minY, minZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, maxX, minY, maxZ).setColor(red, green, blue, alpha);
        buffer.addVertex(m, minX, minY, maxZ).setColor(red, green, blue, alpha);
    }

    /** LevelRendererMixin se call hota hai. */
    public void draw(RenderPass renderPass) {
        if (this.draw == null) return;
        StagedVertexBuffer.ExecuteInfo info = STAGED_BUFFER.getExecuteInfo(this.draw);
        if (info == null) return;

        GpuBufferSlice dynamicTransforms = RenderSystem.getDynamicUniforms()
                .writeTransform(RenderSystem.getModelViewMatrixCopy(), COLOR_MODULATOR, MODEL_OFFSET, TEXTURE_MATRIX);

        renderPass.pushDebugGroup(() -> "OreSeed ore glow");
        renderPass.setPipeline(RenderSystem.getCompiledPipeline(FILLED_THROUGH_WALLS));
        RenderSystem.bindDefaultUniforms(renderPass);
        renderPass.setUniform("DynamicTransforms", dynamicTransforms);
        renderPass.setVertexBuffer(0, info.vertexBuffer().slice());
        renderPass.setIndexBuffer(info.indexBuffer(), info.indexType());
        renderPass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0);
        renderPass.popDebugGroup();
    }

    /** GameRendererMixin se call hota hai. */
    public static void close() {
        STAGED_BUFFER.close();
    }
}
