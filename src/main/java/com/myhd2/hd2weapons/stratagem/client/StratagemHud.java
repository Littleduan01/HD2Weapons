package com.myhd2.hd2weapons.stratagem.client;

import com.myhd2.hd2weapons.stratagem.StratagemDirection;
import com.myhd2.hd2weapons.stratagem.StratagemPhase;
import com.myhd2.hd2weapons.stratagem.StratagemRejectReason;
import com.myhd2.hd2weapons.stratagem.network.StratagemLoadoutPayload;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

import java.util.List;

/**
 * 战备 HUD：**只有左侧那块面板**。
 * <p>
 * <b>没有屏幕中间的框。</b> 早先底部中间有一块"标题 + 方向码 + 状态"的提示框，
 * 实测反馈是"去掉中间那个提示框"—— 它正好压在主视野下缘，输入战备的时候最挡事。
 * 现在状态文字进了面板头部，方向码与"输对变黄 / 输错变红抖一下"的反馈
 * 全部落在面板里对应那一行上。
 * <p>
 * <b>方向码之间打空格</b>（{@code ↑ → ↓ →}）。挤在一起时箭头会糊成一条，
 * 尤其是 {@code ↓→} 这种相邻的。
 * <p>
 * 图标是 {@code tools/hd2_stratagem_icons.py} 从 HD2 的矢量图标转出来的 PNG，
 * 文件名照战备 id 起，所以面板不需要额外的映射表。
 */
public final class StratagemHud implements LayeredDraw.Layer {

    // ---- 左侧面板（按实机参考图比例缩放，保持平直） ----
    private static final int PANEL_PAD = 3;
    private static final int MAX_ROWS = 12;
    /** 头部（状态 / 拒绝原因）那一行的高度。 */
    private static final int HEADER_HEIGHT = 10;

    /** 图标 PNG 的边长（{@code tools/hd2_stratagem_icons.py} 的输出尺寸）。 */
    private static final int ICON_TEXTURE_SIZE = 64;

    /** 方向码之间的间隔（像素）。 */
    private static final int CODE_SPACING = 2;

    // ---- 配色 ----
    private static final int COLOR_PANEL = 0x5A101418;
    private static final int COLOR_ROW_ACTIVE = 0x66225B70;
    private static final int COLOR_ACCENT = 0xFF66D9F5;
    private static final int COLOR_TITLE = 0xFFFFFFFF;
    private static final int COLOR_TEXT = 0xFFE2E8EC;
    private static final int COLOR_DIM = 0xFF8C969E;
    private static final int COLOR_NEXT = 0xFFFFD24A;
    private static final int COLOR_ERROR = 0xFFFF5555;

    /**
     * The progress bar's empty track and its fill.
     *
     * <p>The fill reuses {@link #COLOR_ACCENT}, the same blue as the panel's edge stripe, so the bar
     * reads as part of the panel rather than as a new element. The track is a dark wash rather than a
     * solid colour: it sits on the panel's own background and should recede, not compete with the
     * name above it.
     */
    private static final int COLOR_TRACK = 0x40FFFFFF;
    private static final int COLOR_PROGRESS = 0xFF3FA9F5;

    /** 面板滑入动画进度（0 = 完全收起，1 = 完全展开）。 */
    private float panelProgress;

    @Override
    public void render(GuiGraphics graphics, DeltaTracker delta) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.options.hideGui) {
            return;
        }
        boolean wantPanel = StratagemClientState.panelWanted()
                || StratagemClientState.activeReason() == StratagemRejectReason.NO_VALID_TARGET;
        float step = Math.min(1.0F, delta.getGameTimeDeltaPartialTick(false) * 0.35F);
        panelProgress = Mth.clamp(panelProgress + (wantPanel ? step : -step), 0.0F, 1.0F);

        if (panelProgress > 0.01F) {
            renderPanel(graphics, minecraft.font);
        }
        // 准星旁边那两个小标签保留 —— 它们只在瞄准时出现，而且贴着准星，
        // 不属于"屏幕中间那个提示框"。
        renderAimReticle(graphics, minecraft.font);
        renderAimInfo(graphics, minecraft.font);
    }

    // ------------------------------------------------------------------ 左侧面板

    private void renderPanel(GuiGraphics graphics, Font font) {
        List<StratagemLoadoutPayload.Entry> entries = StratagemClientState.loadout();
        if (entries.isEmpty()) {
            return;
        }
        int guiW = graphics.guiWidth();
        int guiH = graphics.guiHeight();
        // Reference screenshot proportions (flat/straight): ~2.0% left, ~2.8% top, ~15.5% width, ~4.4% row height.
        int panelXTarget = Math.max(6, Math.round(guiW * 0.020F));
        int panelW = Mth.clamp(Math.round(guiW * 0.155F), 116, 175);
        int rowH = Mth.clamp(Math.round(guiH * 0.044F), 18, 22);
        int iconSize = Math.max(12, rowH - 4);
        int y = Math.max(6, Math.round(guiH * 0.028F));
        int rows = Math.min(entries.size(), MAX_ROWS);
        int height = HEADER_HEIGHT + rows * rowH + PANEL_PAD * 2;
        int x = (int) Mth.lerp(panelProgress, -panelW - 4, panelXTarget);

        graphics.fill(x, y, x + panelW, y + height, COLOR_PANEL);
        graphics.fill(x, y, x + 1, y + height, COLOR_ACCENT);

        // 头部：紧凑缩放的状态/指令提示。
        int headerColor = StratagemClientState.activeReason() == StratagemRejectReason.NONE
                ? COLOR_TEXT : COLOR_ERROR;
        float textScale = 0.78F;
        graphics.pose().pushPose();
        graphics.pose().translate(x + PANEL_PAD + 1, y + PANEL_PAD, 0.0F);
        graphics.pose().scale(textScale, textScale, 1.0F);
        graphics.drawString(font, statusText(), 0, 0, headerColor, true);
        graphics.pose().popPose();

        String activeId = StratagemClientState.stratagemId();
        int shake = shakeOffset();
        for (int i = 0; i < rows; i++) {
            StratagemLoadoutPayload.Entry entry = entries.get(i);
            int rowY = y + PANEL_PAD + HEADER_HEIGHT + i * rowH;
            boolean active = entry.id().equals(activeId);
            int cooldown = StratagemClientState.loadoutCooldown(i);
            boolean reinforce = entry.isReinforcement();
            boolean resupplying = reinforce && entry.cooldown() > 0;
            boolean cooling = cooldown > 0 || resupplying;
            if (active) {
                graphics.fill(x + 1, rowY, x + panelW, rowY + rowH - 1, COLOR_ROW_ACTIVE);
            }

            int iconX = x + PANEL_PAD + 1;
            int iconY = rowY + (rowH - iconSize) / 2;
            if (active) {
                graphics.fill(iconX - 1, iconY - 1, iconX + iconSize + 1, iconY + iconSize + 1, COLOR_ACCENT);
            }
            drawIcon(graphics, cooling ? entry.iconGray() : entry.icon(),
                    iconX, iconY, iconSize);

            int textX = iconX + iconSize + 4;
            int availW = x + panelW - PANEL_PAD - textX;
            int nameColor = cooling ? COLOR_DIM : active ? COLOR_TITLE : COLOR_TEXT;

            String rightTag = "";
            int rightColor = COLOR_DIM;
            if (cooldown > 0 && !reinforce) {
                rightTag = String.format("%.1fs", cooldown / 20.0F);
                rightColor = COLOR_ERROR;
            } else if (entry.maxCharges() >= 0) {
                rightTag = entry.charges() + "/" + entry.maxCharges();
            }

            int scaledAvail = Math.max(16, Math.round(availW / textScale));
            int rightW = rightTag.isEmpty() ? 0 : font.width(rightTag) + 4;
            String fittedName = font.plainSubstrByWidth(entry.name(), Math.max(8, scaledAvail - rightW));

            graphics.pose().pushPose();
            graphics.pose().translate(textX, rowY + 2, 0.0F);
            graphics.pose().scale(textScale, textScale, 1.0F);
            graphics.drawString(font, fittedName, 0, 0, nameColor, true);
            if (!rightTag.isEmpty()) {
                graphics.drawString(font, rightTag, scaledAvail - font.width(rightTag), 0, rightColor, true);
            }
            graphics.pose().popPose();

            float progress = StratagemClientState.loadoutProgress(i);
            if (progress > 0.0F && availW > 8) {
                int barY = rowY + rowH - 6;
                int barH = 3;
                graphics.fill(textX, barY, textX + availW, barY + barH, COLOR_TRACK);
                int filled = Math.round(availW * Math.min(1.0F, progress));
                graphics.fill(textX, barY, textX + filled, barY + barH, COLOR_PROGRESS);
            }

            // 方向码：同样按 compact 比例画在名称下方。
            graphics.pose().pushPose();
            graphics.pose().translate(textX + (active ? shake : 0), rowY + rowH - 8, 0.0F);
            graphics.pose().scale(textScale, textScale, 1.0F);
            int codeEnd = drawCode(graphics, font, entry.sequence(), 0, 0, active);
            if (resupplying) {
                long seconds = (cooldown + 19L) / 20L;
                String time = String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60L, seconds % 60L);
                graphics.drawString(font, time, codeEnd + 4, 0, COLOR_ERROR, true);
            }
            graphics.pose().popPose();
        }
    }

    /**
     * 画一串方向码。
     * <p>
     * 只有 {@code active}（= 正在输入的那一件）才吃"输对变黄 / 输错变红"的反馈 ——
     * 别的行显示红黄色只会让人以为它们也出问题了。
     *
     * @param active 这一行是不是当前正在输入的战备
     */
    private int drawCode(GuiGraphics graphics, Font font, String sequence, int x, int y,
                         boolean active) {
        if (sequence == null || sequence.isEmpty()) {
            return x;
        }
        String glyphs = StratagemDirection.glyphs(sequence);
        int entered = active ? StratagemClientState.displayIndex() : -1;
        boolean failed = active && StratagemClientState.inputJustFailed();
        int cursor = x;
        for (int i = 0; i < glyphs.length(); i++) {
            String one = String.valueOf(glyphs.charAt(i));
            int color;
            if (!active) {
                color = COLOR_DIM;
            } else if (failed) {
                color = COLOR_ERROR;
            } else if (i < entered) {
                color = COLOR_NEXT;
            } else {
                color = COLOR_TEXT;
            }
            graphics.drawString(font, one, cursor, y, color, true);
            // 箭头之间留一格 —— 挤在一起时 ↓→ 这种会糊成一条。
            cursor += font.width(one) + CODE_SPACING;
        }
        return cursor;
    }

    /**
     * 输错时的横向抖动偏移。
     * <p>
     * 12 tick 的衰减正弦，幅度 4px → 0。只作用在正在输入那一行的方向码上。
     */
    private static int shakeOffset() {
        int left = StratagemClientState.shakeTicks();
        if (left <= 0) {
            return 0;
        }
        return (int) Math.round(Math.sin(left * 1.4D) * 4.0D * (left / 12.0D));
    }

    // ------------------------------------------------------------------ 准星旁的小标签

    /**
     * 长按右键时，在准星下面显示"这一投多久到"。
     * <p>
     * <b>预计抵达时间是实时的</b>：船在头顶就短、往远处扔就长。
     * 落点本身由粒子在世界里标出来（见 {@code StratagemClientTick.emitAimMarker}）。
     */
    private void renderAimReticle(GuiGraphics graphics, Font font) {
        if (!StratagemClientState.aiming()) {
            return;
        }
        double ticks = StratagemClientState.predictedFlightTicks();
        if (ticks < 0.0D) {
            return;
        }
        Component text = Component.translatable("hd2weapons.stratagem.hud.eta",
                String.format("%.1f", ticks / 20.0D));
        int width = font.width(text) + PANEL_PAD * 2;
        int x = (graphics.guiWidth() - width) / 2;
        int y = graphics.guiHeight() / 2 + 24;
        graphics.fill(x, y, x + width, y + 14, COLOR_PANEL);
        graphics.fill(x, y, x + width, y + 1, COLOR_NEXT);
        graphics.drawString(font, text, x + PANEL_PAD, y + 3, COLOR_NEXT, true);
    }

    /** 准星对着光柱时，显示这一发是什么、还有多久落地。 */
    private void renderAimInfo(GuiGraphics graphics, Font font) {
        var beacon = StratagemClientState.aimTarget();
        if (beacon == null) {
            return;
        }
        int remaining = StratagemClientState.aimTargetImpactTicks();
        if (remaining < 0) {
            return;
        }
        String id = beacon.stratagemId();
        StratagemLoadoutPayload.Entry entry = null;
        for (StratagemLoadoutPayload.Entry candidate : StratagemClientState.loadout()) {
            if (candidate.id().equals(id)) {
                entry = candidate;
                break;
            }
        }
        Component name = entry != null ? Component.literal(entry.name())
                : Component.literal(id.isEmpty() ? "?" : id);
        Component eta = Component.translatable("hd2weapons.stratagem.hud.impact",
                String.format("%.1f", remaining / 20.0F));

        int icon = 26;
        int textWidth = Math.max(font.width(name), font.width(eta));
        int width = icon + 8 + textWidth + PANEL_PAD * 2;
        int height = Math.max(icon, 22) + PANEL_PAD * 2;
        int x = graphics.guiWidth() / 2 + 14;
        int y = graphics.guiHeight() / 2 + 12;

        int accent = StratagemBeaconRenderer.isBlueBeam(id) ? COLOR_ACCENT : COLOR_ERROR;
        graphics.fill(x, y, x + width, y + height, COLOR_PANEL);
        graphics.fill(x, y, x + 2, y + height, accent);
        if (entry != null) {
            drawIcon(graphics, entry.icon(), x + PANEL_PAD, y + PANEL_PAD, icon);
        }
        int textX = x + PANEL_PAD + icon + 6;
        graphics.drawString(font, name, textX, y + PANEL_PAD + 1, COLOR_TITLE, true);
        graphics.drawString(font, eta, textX, y + PANEL_PAD + 12, accent, true);
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 画一张图标贴图。
     * <p>
     * <b>为什么不能图省事用那条"短"重载。</b>
     * {@code blit(tex, x, y, u, v, w, h, texW, texH)} 会把 {@code w/h} **当成
     * 贴图像素宽高**（uWidth/vHeight）往下传 —— 于是 {@code w=20} 在 64x64 的图上
     * 只采到左上角 20x20 像素，拉伸成 20x20。
     * 症状就是实测反馈的"图标只看到左边一小点"。
     * <p>
     * 正确的调用必须把 {@code uWidth/vHeight} 显式给成**整张贴图的尺寸**。
     */
    private static void drawIcon(GuiGraphics graphics, ResourceLocation texture,
                                 int x, int y, int size) {
        graphics.blit(texture, x, y, size, size, 0.0F, 0.0F,
                ICON_TEXTURE_SIZE, ICON_TEXTURE_SIZE, ICON_TEXTURE_SIZE, ICON_TEXTURE_SIZE);
    }

    /**
     * 面板头部那行字。
     * <p>
     * <b>拒绝原因优先于阶段文字。</b> 一次被拒的请求之后阶段往往还是 IDLE，
     * 如果先画阶段文字，玩家看到的是"什么都没发生"—— 而实际发生的是"你被拒了"。
     */
    private static Component statusText() {
        StratagemPhase phase = StratagemClientState.displayPhase();
        StratagemRejectReason reason = StratagemClientState.activeReason();
        if (reason != StratagemRejectReason.NONE) {
            return Component.translatable(reason.translationKey());
        }
        float seconds = StratagemClientState.remainingDuration() / 20.0F;
        // ⚠️ **"还有打击在天上"优先于"正在输入 / 准备投出"。**
        //
        // 投出之后服务端会立刻重开一次输入会话（phase 变成 INPUTTING），而玩家也
        // 可能已经凑好码、球在手上（READY_TO_THROW）—— 这两种情况下呼叫都还在飞，
        // 面板头部该显示的是"正在进行 + 倒计时"（实测反馈要求）。
        //
        // 判据：会话阶段 **且** remainingDuration() > 0。后者只在服务端下发了
        // durationOverride 时才非零，而下发它的地方（onBeaconLanded / onShellImpact）
        // 正好就是"呼叫在天上"的那两处。所以这个组合精确等价于
        // "玩家在输入/待投，同时有呼叫在飞"。
        if (seconds > 0.0F
                && (phase == StratagemPhase.INPUTTING
                        || phase == StratagemPhase.READY_TO_THROW)) {
            return Component.translatable("hd2weapons.stratagem.hud.executing",
                    String.format("%.1f", seconds));
        }
        return switch (phase) {
            case IDLE -> Component.translatable("hd2weapons.stratagem.hud.idle");
            case INPUTTING -> Component.translatable("hd2weapons.stratagem.hud.inputting");
            // 投掷用鼠标：左键丢、长按右键瞄准。
            case READY_TO_THROW -> Component.translatable("hd2weapons.stratagem.hud.ready");
            case BEACON_ACTIVE -> Component.translatable("hd2weapons.stratagem.hud.flight");
            case CALLING_IN -> Component.translatable("hd2weapons.stratagem.hud.calling",
                    String.format("%.1f", seconds));
            // 第一发落地之后切到"打击进行中 + 剩余秒数"（实测反馈要求）。
            case EXECUTING -> Component.translatable("hd2weapons.stratagem.hud.executing",
                    String.format("%.1f", seconds));
            case COOLDOWN -> Component.translatable("hd2weapons.stratagem.hud.cooldown",
                    String.format("%.1f", seconds));
        };
    }
}
