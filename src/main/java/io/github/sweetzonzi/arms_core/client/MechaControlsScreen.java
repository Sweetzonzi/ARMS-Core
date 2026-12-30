package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.client.ControlProfile.Facing;
import io.github.sweetzonzi.arms_core.client.ControlProfile.Movement;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.MultiLineLabel;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 模组列表中的操控设置。切页和缩放保留草稿，只有按下完成才写入配置。 */
final class MechaControlsScreen extends Screen {
    private static final List<LocomotionMode> MODES = List.of(
            LocomotionMode.WALK, LocomotionMode.DRIVE, LocomotionMode.SLIDE, LocomotionMode.SKIM, LocomotionMode.HOVER, LocomotionMode.FLIGHT);
    private static final List<CombatPose> POSES = List.of(CombatPose.values());
    private static final int GAP = 4;
    private final Screen parent;
    private final Map<ARMSClientConfig.Row, ControlProfile> draft = new HashMap<>();
    private LocomotionMode mode = LocomotionMode.WALK;
    private int left, top, span, labelWidth, column;
    private MultiLineLabel hint;
    private boolean autoLock = ARMSClientConfig.AUTO_LOCK.get();

    MechaControlsScreen(Screen parent) {
        super(text("title"));
        this.parent = parent;
    }

    private static Component text(String name) {
        return Component.translatable("controls.arms_core." + name);
    }

    @Override
    protected void init() {
        span = Math.min(400, width - 20);
        left = (width - span) / 2;
        top = Math.max(0, (height - 216) / 2);
        labelWidth = span / 4;
        column = (span - labelWidth - GAP) / 2;
        int tab = (span + GAP) / MODES.size();
        for (int i = 0; i < MODES.size(); i++) {
            var target = MODES.get(i);
            var button = Button.builder(text(target.molangName()), b -> {
                mode = target;
                rebuildWidgets();
            }).bounds(left + i * tab, top + 22, tab - GAP, 20).build();
            button.active = mode != target;
            addRenderableWidget(button);
        }
        for (int i = 0; i < POSES.size(); i++) addRow(POSES.get(i), top + 69 + 25 * i);
        hint = MultiLineLabel.create(font, text(mode == LocomotionMode.DRIVE ? "drive_hint"
                : mode == LocomotionMode.FLIGHT ? "flight_hint" : "hint"), span);

        addRenderableWidget(CycleButton.onOffBuilder(autoLock)
                .create(left, top + 167, span, 20, text("auto_lock"), (button, value) -> autoLock = value));
        int size = (span - 2 * GAP) / 3;
        addRenderableWidget(Button.builder(text("reset"), b -> {
            autoLock = ARMSClientConfig.AUTO_LOCK.getDefault();
            for (var pose : POSES) draft.put(ARMSClientConfig.row(mode, pose), ControlProfile.defaults(mode, pose));
            rebuildWidgets();
        }).bounds(left, top + 193, size, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(left + size + GAP, top + 193, size, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> {
            boolean changed = autoLock != ARMSClientConfig.AUTO_LOCK.get();
            if (changed) ARMSClientConfig.AUTO_LOCK.set(autoLock);
            for (var entry : draft.entrySet()) changed |= entry.getKey().write(entry.getValue());
            if (changed) ARMSClientConfig.SPEC.save();
            onClose();
        }).bounds(left + span - size, top + 193, size, 20).build());
    }

    private void addRow(CombatPose pose, int y) {
        var row = ARMSClientConfig.row(mode, pose);
        var profile = draft.computeIfAbsent(row, ARMSClientConfig.Row::read);
        var label = text(ARMSClientConfig.key(pose));
        int x = left + labelWidth;
        var facing = profile.facing() == null ? null
                : CycleButton.<Facing>builder(value -> text(value == Facing.VIEW ? "view" : "movement"))
                        .withValues(Facing.values()).withInitialValue(profile.facing()).displayOnlyValue()
                        .create(x + column + GAP, y, column, 20, CommonComponents.joinForNarration(label, text("facing")),
                                (button, value) -> draft.put(row, new ControlProfile(draft.get(row).movement(), value)));
        addRenderableWidget(CycleButton.<Movement>builder(value -> text(value == Movement.CAMERA ? "camera" : "body"))
                .withValues(Movement.values()).withInitialValue(profile.movement()).displayOnlyValue()
                .create(x, y, facing == null ? span - labelWidth : column, 20,
                        CommonComponents.joinForNarration(label, text("reference")), (button, value) -> {
                            var next = new ControlProfile(value, draft.get(row).facing());
                            draft.put(row, next);
                            if (facing != null) updateFacing(facing, next);
                        }));
        if (facing != null) {
            updateFacing(facing, profile);
            addRenderableWidget(facing);
        }
    }

    private static void updateFacing(CycleButton<Facing> button, ControlProfile profile) {
        button.setValue(profile.facing());
        button.active = profile.movement() == Movement.CAMERA;
        button.setTooltip(button.active ? null : Tooltip.create(text("locked")));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, top + 3, 0xFFFFFF);
        int tab = (span + GAP) / MODES.size();
        int selected = left + MODES.indexOf(mode) * tab;
        graphics.fill(selected, top + 43, selected + tab - GAP, top + 45, 0xFFFFCC55);
        int x = left + labelWidth;
        int referenceWidth = mode == LocomotionMode.DRIVE ? span - labelWidth : column;
        graphics.drawString(font, text("state"), left + GAP, top + 55, 0xFFCC55);
        graphics.drawCenteredString(font, text("reference"), x + referenceWidth / 2, top + 55, 0xFFCC55);
        if (mode != LocomotionMode.DRIVE) {
            graphics.drawCenteredString(font, text("facing"), x + column + GAP + column / 2, top + 55, 0xFFCC55);
        }
        for (int i = 0; i < POSES.size(); i++) {
            graphics.drawString(font, text(ARMSClientConfig.key(POSES.get(i))), left + GAP, top + 75 + 25 * i, 0xFFFFFF);
        }
        hint.renderCentered(graphics, width / 2, top + 143, 10, 0xCCCCCC);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
