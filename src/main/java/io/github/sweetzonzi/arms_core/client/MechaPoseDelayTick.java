package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.machine_max.client.render.AssemblyEffects;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.List;

/**
 * 客户端呈现位姿的推进点：每客户端 tick 一次，把全部 {@link ArmsCore} 的呈现样对沿时间轴推进一步。
 *
 * <h3>为什么相位必须早于实体 tick，而不是 {@code LevelTickEvent.Post}</h3>
 * {@code Minecraft#tick} 的相位顺序是「{@code runAllTasks()}（同步包在这里应用）→
 * {@code ClientTickEvent.Pre} → {@code level.tickEntities()} → {@code level.tick()}
 * （其末端触发 {@code LevelTickEvent.Post}）→ 渲染」。两个相位读取装配体的呈现样对：
 * <ul>
 *   <li>{@code client/ClientHostPoseEvents.java#applySyncedPose} 在 {@code PlayerTickEvent.Post}
 *       （属于 {@code tickEntities} 这一段）把宿主实体摆到呈现区间的右端。</li>
 *   <li>{@code common/ArmsCore.java#tickBody} 在 level tick 末端采样右端位置用于动画 LOD。</li>
 * </ul>
 * 在实体 tick 前推进样对，宿主能在本 tick 使用最新的右端样本。
 * 零件渲染读各自的呈现样对，见 {@link MechaPlayerRenderer}。
 *
 * <h3>为什么暂停时要跳过</h3>
 * 暂停时游戏时间不前进（{@code partialTick} 冻结），但 {@code Minecraft#tick} 仍在跑。
 * 缓冲的余量按「真实前进的 tick」消耗，暂停期间照常推进会把余量吃光，恢复后第一次掉包就退化成停帧。
 *
 * @author Sweetzonzi
 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
@OnlyIn(Dist.CLIENT)
public final class MechaPoseDelayTick {

    private MechaPoseDelayTick() {
    }

    /**
     * 客户端主线程在子部件推进后、实体更新前推进机体游标。按呈现帧定位足音，并向整体效果提交位置和速度。
     * @param event 客户端刻初事件，暂停期间跳过
     */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void onClientTickPre(ClientTickEvent.Pre event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.isPaused()) return;
        for (ArmsCore core : MechaCoreRegistry.clientPresentationCores(minecraft.level)) {
            var events = core.advancePresentationPose();
            var motion = core.getPresentedMotion();
            if (motion != null) {
                if (!events.isEmpty()) playFootsteps(core, events);
                AssemblyEffects.submit(core, new Vec3(motion.centerX(), motion.centerY(), motion.centerZ()),
                        new Vec3(motion.x(), motion.y(), motion.z()));
            }
        }
    }

    /**
     * 客户端主线程按呈现足端的位置播放本地声音。同一同步帧含整机着地时跳过逐腿脚步。
     * @param core 玩家或镜像机体
     * @param events 与呈现位姿对齐的有序动作
     */
    private static void playFootsteps(ArmsCore core, List<MotionEvent> events) {
        boolean landed = events.size() > 1 && events.stream().anyMatch(MotionEvent::isLanding);
        var assembly = core.getMechaControl().getLocomotion();
        for (var event : events) {
            if (event.foot() < 0 || landed && event.kind() == MotionEvent.Kind.STEP) continue;
            var source = assembly.walkSoundSource(event.foot());
            if (source == null) continue;
            var sound = source.sounds().sound(event.kind()).orElse(null);
            if (sound == null) continue;
            var pos = source.sole().getPresentationPosition();
            core.getLevel().playLocalSound(pos.x, pos.y, pos.z, sound, SoundSource.PLAYERS,
                    event.isLanding() ? 1f : .8f, 1f, false);
        }
    }
}
