package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.client.ControlProfile.Facing;
import io.github.sweetzonzi.arms_core.client.ControlProfile.Movement;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;

/** 客户端独立保存每种驱动方式的三套输入偏好。 */
@Mod(value = ARMS.MOD_ID, dist = Dist.CLIENT)
public final class ARMSClientConfig {
    private static final EnumMap<LocomotionMode, EnumMap<CombatPose, Row>> CONTROLS = new EnumMap<>(LocomotionMode.class);
    static final ModConfigSpec SPEC;
    static final ModConfigSpec.BooleanValue AUTO_LOCK;

    static {
        var builder = new ModConfigSpec.Builder();
        builder.push("controls");
        AUTO_LOCK = builder.comment("Acquire hostile targets near the reticle in combat, including after target loss.")
                .define("auto_lock", true);
        for (var mode : LocomotionMode.values()) {
            var rows = new EnumMap<CombatPose, Row>(CombatPose.class);
            builder.push(mode.molangName());
            for (var pose : CombatPose.values()) {
                String name = key(pose);
                var defaults = ControlProfile.defaults(mode, pose);
                var movement = builder.comment(mode == LocomotionMode.DRIVE
                                ? "CAMERA follows movement and allows reverse while aiming. BODY uses throttle and steering."
                                : "Direction keys are relative to the camera or the body. BODY requires VIEW facing.")
                        .defineEnum("movement." + name, defaults.movement());
                var facing = defaults.facing() == null ? null
                        : builder.comment("Third-person facing. First person follows the view.")
                                .defineEnum("facing." + name, defaults.facing());
                rows.put(pose, new Row(movement, facing));
            }
            builder.pop();
            CONTROLS.put(mode, rows);
        }
        builder.pop();
        SPEC = builder.build();
    }

    public ARMSClientConfig(IEventBus bus, ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, SPEC);
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new MechaControlsScreen(parent));
        bus.addListener(ARMSClientConfig::onConfig);
    }

    static String key(CombatPose pose) {
        return switch (pose) {
            case READY -> "normal";
            case HIP -> "hip";
            case AIM -> "aiming";
        };
    }

    static Row row(LocomotionMode mode, CombatPose pose) {
        return CONTROLS.get(mode).get(pose);
    }

    /** 文件手改也要满足跨字段约束。仅在确需修正时保存，保存本身会触发重载事件。 */
    private static void onConfig(ModConfigEvent event) {
        if (event.getConfig().getSpec() != SPEC || event instanceof ModConfigEvent.Unloading) return;
        boolean changed = false;
        for (var rows : CONTROLS.values()) {
            for (var row : rows.values()) changed |= row.write(row.read());
        }
        if (changed) SPEC.save();
    }

    record Row(ModConfigSpec.EnumValue<Movement> movement, @Nullable ModConfigSpec.EnumValue<Facing> facing) {
        ControlProfile read() {
            return new ControlProfile(movement.get(), facing == null ? null : facing.get());
        }

        boolean write(ControlProfile profile) {
            boolean changed = false;
            if (movement.get() != profile.movement()) {
                movement.set(profile.movement());
                changed = true;
            }
            if (facing != null && facing.get() != profile.facing()) {
                facing.set(profile.facing());
                changed = true;
            }
            return changed;
        }
    }
}
