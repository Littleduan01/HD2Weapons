package com.myhd2.hd2weapons.client;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.lwjgl.system.MemoryUtil;

/**
 * Batches many explosion layers (each with its own time phase, intensity, shader param and
 * mode) into a single static-stride dynamic GPU {@link VertexBuffer} upload.
 *
 * <p>Vertex layout (40 bytes): Position(3f) + UV0(2f) + Color(4B) + BlastExtra(4f: time, intensity, param, mode).
 * Geometry is emitted through the existing {@code HD2VfxMesh} helpers into a short-lived
 * {@code POSITION_TEX_COLOR} {@link BufferBuilder} part; each part is copied into our own native
 * {@link ByteBufferBuilder} and closed immediately before the next {@code Tesselator.begin()} call
 * (because Tesselator reuses its internal native memory across parts).
 */
@OnlyIn(Dist.CLIENT)
public final class BlastMeshBatch implements AutoCloseable {

    /** Must match the order of {@code in} declarations in {@code blast_vfx.vsh}. */
    public static final VertexFormat FORMAT = VertexFormat.builder()
            .add("Position", VertexFormatElement.POSITION)
            .add("UV0", VertexFormatElement.UV0)
            .add("Color", VertexFormatElement.COLOR)
            .add("BlastExtra", blastExtraElement())
            .build();

    private static final int SRC_STRIDE = DefaultVertexFormat.POSITION_TEX_COLOR.getVertexSize();
    private static final int DST_STRIDE = 40;
    private static final VertexFormat.Mode MODE = VertexFormat.Mode.TRIANGLES;

    private static VertexFormatElement blastExtraElement() {
        return VertexFormatElement.register(
                VertexFormatElement.findNextId(),
                0,
                VertexFormatElement.Type.FLOAT,
                VertexFormatElement.Usage.GENERIC,
                4);
    }

    @FunctionalInterface
    public interface Emitter {
        void emit(BufferBuilder buf);
    }

    private final ByteBufferBuilder mem = new ByteBufferBuilder(512 * 1024);
    private int vertexCount;
    private boolean closed;

    /** Builds one part with Tesselator and immediately merges it into this batch, closing the part. */
    public void add(float timeSec, float intensity, float param, float mode, Emitter emitter) {
        BufferBuilder buf = Tesselator.getInstance().begin(MODE, DefaultVertexFormat.POSITION_TEX_COLOR);
        emitter.emit(buf);
        MeshData part = buf.build();
        if (part == null) {
            return;
        }
        try {
            append(part, timeSec, intensity, param, mode);
        } finally {
            part.close();
        }
    }

    private void append(MeshData part, float timeSec, float intensity, float param, float mode) {
        int n = part.drawState().vertexCount();
        if (n <= 0) {
            return;
        }
        var src = part.vertexBuffer();
        long srcAddr = MemoryUtil.memAddress(src, src.position());
        for (int i = 0; i < n; i++) {
            long dst = mem.reserve(DST_STRIDE);
            MemoryUtil.memCopy(srcAddr + (long) i * SRC_STRIDE, dst, SRC_STRIDE);
            MemoryUtil.memPutFloat(dst + 24, timeSec);
            MemoryUtil.memPutFloat(dst + 28, intensity);
            MemoryUtil.memPutFloat(dst + 32, param);
            MemoryUtil.memPutFloat(dst + 36, mode);
        }
        vertexCount += n;
    }

    /** Uploads accumulated vertices into {@code vbo}; returns true when non-empty. */
    public boolean uploadTo(VertexBuffer vbo) {
        if (closed || vertexCount == 0) {
            return false;
        }
        var drawState = new MeshData.DrawState(
                FORMAT, vertexCount, MODE.indexCount(vertexCount), MODE, VertexFormat.IndexType.least(vertexCount));
        MeshData mesh = new MeshData(mem.build(), drawState);
        // VertexBuffer.upload() writes attribute pointers and binds the sequential EBO onto whichever
        // VAO is CURRENTLY bound — it does NOT bind its own VAO for you. drawBatchVbo() later calls
        // vbo.bind() to switch to this VBO's own VAO, which would still have a 0-byte EBO and unset
        // attribute pointers if we don't bind it during upload (caused GL_INVALID_OPERATION + NVIDIA
        // glDrawElements EXCEPTION_ACCESS_VIOLATION on 380mm impact).
        // VertexBuffer.upload closes the MeshData (and its Result slice) in its own finally block.
        vbo.bind();
        try {
            vbo.upload(mesh);
        } finally {
            VertexBuffer.unbind();
        }
        return true;
    }

    public boolean isEmpty() {
        return vertexCount == 0;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            mem.close();
        }
    }
}
