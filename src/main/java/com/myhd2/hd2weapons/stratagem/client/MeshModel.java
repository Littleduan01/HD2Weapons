package com.myhd2.hd2weapons.stratagem.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.myhd2.hd2weapons.HD2Weapons;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;

import java.io.Reader;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Static GPU-backed triangle mesh loader.
 *
 * <p>Uploads normalized HD2 triangle meshes (Super Destroyer, orbital shells, stratagem balls)
 * once into a static {@link VertexBuffer} VBO instead of re-submitting every triangle on CPU
 * each frame, while preserving raw arrays as a fallback for custom {@code MultiBufferSource}s.
 */
public final class MeshModel {

    private static final String DIRECTORY = "mesh";
    private static final Map<ResourceLocation, MeshModel> CACHE = new HashMap<>();

    private final float[] positions;
    private final float[] normals;
    private final float[] uvs;
    private final int[] indices;
    private final float[] size;
    private final ResourceLocation texture;
    private final String source;
    private static final int MAX_LIGHT_VBOS_PER_MODEL = 16;
    private final Map<Long, VertexBuffer> lightVbos = new LinkedHashMap<>(16, 0.75F, true);
    private final Map<Long, Boolean> failedKeys = new HashMap<>();
    private VertexBuffer fallbackVbo;
    private boolean vboFailed;

    private MeshModel(float[] positions, float[] normals, float[] uvs, int[] indices,
                      float[] size, ResourceLocation texture, String source) {
        this.positions = positions;
        this.normals = normals;
        this.uvs = uvs;
        this.indices = indices;
        this.size = size;
        this.texture = texture;
        this.source = source;
    }

    public float[] positions() { return positions; }
    public float[] normals() { return normals; }
    public float[] uvs() { return uvs; }
    public int[] indices() { return indices; }
    public float[] size() { return size; }
    public ResourceLocation texture() { return texture; }
    public String source() { return source; }
    public int triangleCount() { return indices.length / 3; }

    /** Lazily builds/uploads the static GPU VBO for exact (light, overlay) pair; small LRU bound. */
    VertexBuffer vbo(int light, int overlay) {
        long key = ((long) light << 32) | (overlay & 0xffffffffL);
        VertexBuffer cached = lightVbos.get(key);
        if (cached != null || failedKeys.containsKey(key) || indices.length < 3) {
            return cached;
        }
        if (lightVbos.size() >= MAX_LIGHT_VBOS_PER_MODEL) {
            // Rebuild transient light-only caches rather than retaining stale VBOs.
            for (VertexBuffer vb : lightVbos.values()) {
                if (vb != null) vb.close();
            }
            lightVbos.clear();
        }
        try {
            BufferBuilder buf = Tesselator.getInstance().begin(
                    VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.NEW_ENTITY);
            for (int i = 0; i < indices.length; i += 3) {
                for (int k = 0; k < 3; k++) {
                    int v = indices[i + k];
                    buf.addVertex(positions[v * 3], positions[v * 3 + 1], positions[v * 3 + 2])
                            .setColor(255, 255, 255, 255)
                            .setUv(uvs[v * 2], uvs[v * 2 + 1])
                            .setOverlay(overlay)
                            .setLight(light)
                            .setNormal(normals[v * 3], normals[v * 3 + 1], normals[v * 3 + 2]);
                }
            }
            MeshData built = buf.build();
            if (built == null) {
                failedKeys.put(key, Boolean.TRUE);
                return null;
            }
            VertexBuffer vb = new VertexBuffer(VertexBuffer.Usage.STATIC);
            try {
                vb.bind();
                vb.upload(built);
            } finally {
                VertexBuffer.unbind();
            }
            lightVbos.put(key, vb);
            return vb;
        } catch (RuntimeException ex) {
            failedKeys.put(key, Boolean.TRUE);
            HD2Weapons.logger().warn("[HD2Weapons] static VBO upload failed; using CPU fallback", ex);
            return null;
        }
    }

    private void close() {
        for (VertexBuffer vb : lightVbos.values()) {
            if (vb != null) vb.close();
        }
        lightVbos.clear();
        failedKeys.clear();
        if (fallbackVbo != null) {
            fallbackVbo.close();
            fallbackVbo = null;
        }
        vboFailed = false;
    }

    public static MeshModel get(String name) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(HD2Weapons.MOD_ID, name);
        if (CACHE.containsKey(id)) {
            return CACHE.get(id);
        }
        MeshModel model = load(id);
        CACHE.put(id, model);
        return model;
    }

    /** Releases all GPU VBOs on resource reload / shutdown. */
    public static void clearCache() {
        for (MeshModel model : CACHE.values()) {
            if (model != null) {
                model.close();
            }
        }
        CACHE.clear();
    }

    private static MeshModel load(ResourceLocation id) {
        ResourceLocation file = ResourceLocation.fromNamespaceAndPath(id.getNamespace(),
                DIRECTORY + "/" + id.getPath() + ".json");
        try {
            Optional<Resource> resource = Minecraft.getInstance().getResourceManager()
                    .getResource(file);
            if (resource.isEmpty()) {
                HD2Weapons.logger().error("[HD2Weapons] mesh {} not found at {}", id, file);
                return null;
            }
            try (Reader reader = resource.get().openAsReader()) {
                JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                float[] positions = floats(json.getAsJsonArray("positions"));
                float[] normals = floats(json.getAsJsonArray("normals"));
                float[] uvs = floats(json.getAsJsonArray("uvs"));
                int[] indices = ints(json.getAsJsonArray("indices"));
                float[] size = floats(json.getAsJsonArray("size"));
                ResourceLocation texture = ResourceLocation.parse(
                        json.get("texture").getAsString());
                String source = json.has("_source") ? json.get("_source").getAsString() : "?";
                HD2Weapons.logger().info(
                        "[HD2Weapons] mesh {} loaded: {} tri(s), bbox {}x{}x{}, source: {}",
                        id, indices.length / 3,
                        String.format("%.2f", size[0]), String.format("%.2f", size[1]),
                        String.format("%.2f", size[2]), source);
                return new MeshModel(positions, normals, uvs, indices, size, texture, source);
            }
        } catch (Exception e) {
            HD2Weapons.logger().error("[HD2Weapons] failed to load mesh {}", id, e);
            return null;
        }
    }

    private static float[] floats(JsonArray array) {
        float[] out = new float[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).getAsFloat();
        }
        return out;
    }

    private static int[] ints(JsonArray array) {
        int[] out = new int[array.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = array.get(i).getAsInt();
        }
        return out;
    }
}
