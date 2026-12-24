package io.github.sweetzonzi.arms_core.common.command;

import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.debug.MechaStateTrace;
import io.github.sweetzonzi.arms_core.common.debug.MechaTelemetry;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrameModule;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.Locale;
import java.util.UUID;

/**
 * {@code /arms} 服务端调试命令负责创建与绑定机体、写输入快照、投递事件和位姿录制。
 * 输入快照和事件经 {@link ArmsCore} 的入口交给物理线程消费。
 * <p>
 * 子命令：
 * <ul>
 *   <li>{@code /arms spawn [frame]} —— 在命令执行者脚底创建并绑定机体，省略素体时使用
 *       {@link ArmsCore#DEFAULT_FRAME_ID}</li>
 *   <li>{@code /arms list} —— 列出当前维度的装配体</li>
 *   <li>{@code /arms remove [uuid]} —— 注销装配体（省略 uuid 时注销全部）</li>
 *   <li>{@code /arms move <forward> <strafe> [yaw]} —— 写移动输入快照</li>
 *   <li>{@code /arms jump <held> <released>} —— 写跳跃按住状态；{@code released=true} 时另投递
 *       {@link MechaEvent#JUMP_RELEASE} 松开边沿</li>
 *   <li>{@code /arms stop} —— 恢复空快照</li>
 *   <li>{@code /arms event <name>} —— 投递一个离散事件</li>
 *   <li>{@code /arms control <uuid>} —— 把控制权交给命令执行者</li>
 *   <li>{@code /arms debug record [start|stop]} —— 开/停服务端位姿录制（CSV，见
 *       {@link io.github.sweetzonzi.arms_core.common.debug.MechaTelemetry}）</li>
 *   <li>{@code /arms debug state start|stop} —— 记录逻辑与表现状态机转移（CSV）</li>
 * </ul>
 *
 * @author Sweetzonzi
 */
@EventBusSubscriber(modid = ARMS.MOD_ID)
public final class ArmsCoreDebugCommand {

    private ArmsCoreDebugCommand() {
    }

    private static final SimpleCommandExceptionType NO_CORE =
            new SimpleCommandExceptionType(Component.literal("当前维度没有装配体；先用 /arms spawn 创建"));
    private static final SimpleCommandExceptionType UNKNOWN_CORE =
            new SimpleCommandExceptionType(Component.literal("找不到该 UUID 的装配体"));
    private static final SimpleCommandExceptionType UNKNOWN_EVENT =
            new SimpleCommandExceptionType(Component.literal("未知事件名；可用 /arms event 查看补全列表"));
    private static final SimpleCommandExceptionType NOT_SERVER =
            new SimpleCommandExceptionType(Component.literal("本命令只能在服务端执行"));
    private static final SimpleCommandExceptionType ENTITY_OWNED =
            new SimpleCommandExceptionType(Component.literal("无人承载装配体属于 ArmsEntity，不能把控制权交给玩家"));
    private static final SuggestionProvider<CommandSourceStack> FRAME_SUGGESTIONS =
            (ctx, builder) -> SharedSuggestionProvider.suggestResource(ArmsFrameModule.INSTANCE.ids(false), builder);

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("arms")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("spawn").executes(ctx -> spawn(ctx, ArmsCore.DEFAULT_FRAME_ID))
                        .then(Commands.argument("frame", ResourceLocationArgument.id())
                                .suggests(FRAME_SUGGESTIONS)
                                .executes(ctx -> spawn(ctx, ResourceLocationArgument.getId(ctx, "frame")))))
                .then(Commands.literal("entity")
                        .then(Commands.literal("spawn")
                                .executes(ctx -> spawnEntity(ctx, ArmsCore.DEFAULT_FRAME_ID))
                                .then(Commands.argument("frame", ResourceLocationArgument.id())
                                        .suggests(FRAME_SUGGESTIONS)
                                        .executes(ctx -> spawnEntity(ctx,
                                                ResourceLocationArgument.getId(ctx, "frame"))))))
                .then(Commands.literal("list").executes(ArmsCoreDebugCommand::list))
                .then(Commands.literal("remove")
                        .executes(ctx -> remove(ctx, null))
                        .then(Commands.argument("uuid", StringArgumentType.string())
                                .executes(ctx -> remove(ctx, StringArgumentType.getString(ctx, "uuid")))))
                .then(Commands.literal("move")
                        .then(Commands.argument("forward", FloatArgumentType.floatArg(-1f, 1f))
                                .then(Commands.argument("strafe", FloatArgumentType.floatArg(-1f, 1f))
                                        .executes(ctx -> move(ctx, 0f))
                                        .then(Commands.argument("yaw", FloatArgumentType.floatArg())
                                                .executes(ctx -> move(ctx, FloatArgumentType.getFloat(ctx, "yaw")))))))
                .then(Commands.literal("jump")
                        .then(Commands.argument("held", BoolArgumentType.bool())
                                .then(Commands.argument("released", BoolArgumentType.bool())
                                        .executes(ArmsCoreDebugCommand::jump))))
                .then(Commands.literal("stop").executes(ArmsCoreDebugCommand::stop))
                .then(Commands.literal("event")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (MechaEvent value : MechaEvent.values()) {
                                        builder.suggest(value.name().toLowerCase(Locale.ROOT));
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ArmsCoreDebugCommand::postEvent)))
                .then(Commands.literal("control")
                        .then(Commands.argument("uuid", StringArgumentType.string())
                                .executes(ArmsCoreDebugCommand::control)))
                .then(Commands.literal("debug")
                        .then(Commands.literal("record")
                                .executes(ctx -> record(ctx, null))
                                .then(Commands.literal("start").executes(ctx -> record(ctx, true)))
                                .then(Commands.literal("stop").executes(ctx -> record(ctx, false))))
                        .then(Commands.literal("state")
                                .then(Commands.literal("start").executes(ctx -> stateTrace(ctx, true)))
                                .then(Commands.literal("stop").executes(ctx -> stateTrace(ctx, false))))));
    }

    // ==========================================
    // 生命周期子命令
    // ==========================================

    private static int spawn(CommandContext<CommandSourceStack> ctx, ResourceLocation frameId) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) throw NOT_SERVER.create();
        ServerLevel level = source.getLevel();

        UUID coreId = UUID.randomUUID();
        if (ArmsFrameModule.INSTANCE.get(false, frameId) == null) {
            throw new SimpleCommandExceptionType(Component.literal("找不到素体 " + frameId)).create();
        }
        ArmsCore core = ArmsCore.fromFrame(level, coreId, frameId, new Transform());

        // 出生点：目标脚底位置 + HALF_TOTAL = 控制器碰撞体中心
        float[] center = MechaBodyPreset.controllerCenterFromFeet(
                (float) player.getX(), (float) player.getY(), (float) player.getZ());

        // 先绑定再注册：创建包携带真实 hostEntityId，客户端据此认出自己的机体。
        // 绑定同时使执行者成为控制者，这样 /arms move 与上行包都能驱动它。
        ArmsCore.bindHostOf(player, core);
        MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
        MechaCoreRegistry.enterPhysicsSpace(core,
                new Vector3f(center[0], center[1], center[2]));

        source.sendSuccess(() -> Component.literal("已创建装配体 " + coreId), true);
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ServerLevel level = source.getLevel();
        var cores = MechaCoreRegistry.snapshot(level);
        if (cores.isEmpty()) {
            source.sendSuccess(() -> Component.literal("当前维度没有装配体"), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal("当前维度装配体：" + cores.size()), false);
        for (ArmsCore core : cores) {
            var data = core.getSyncedData();
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                            "  %s pos=%s posture=%s gait=%s vertical=%s mode=%s modes=%d energy=%.1f",
                            core.getAssemblyId(),
                            data.get(ArmsCore.DATA_POS),
                            data.get(ArmsCore.DATA_POSTURE),
                            data.get(ArmsCore.DATA_GAIT),
                            data.get(ArmsCore.DATA_VERTICAL),
                            data.get(ArmsCore.DATA_LOCOMOTION_MODE),
                            data.get(ArmsCore.DATA_LOCOMOTION_MODES),
                            data.get(ArmsCore.DATA_ENERGY))), false);
        }
        return cores.size();
    }

    private static int spawnEntity(CommandContext<CommandSourceStack> ctx, ResourceLocation frameId)
            throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerLevel level = source.getLevel();
        if (ArmsFrameModule.INSTANCE.get(false, frameId) == null) {
            throw new SimpleCommandExceptionType(Component.literal("找不到素体 " + frameId)).create();
        }
        var position = source.getPosition();
        float[] center = MechaBodyPreset.controllerCenterFromFeet(
                (float) position.x, (float) position.y, (float) position.z);
        ArmsEntity entity = ArmsEntity.spawn(level, frameId,
                new Vector3f(center[0], center[1], center[2]), source.getRotation().y);
        source.sendSuccess(() -> Component.literal("已生成无人装配体 " + entity.getCoreId()
                + "（实体 #" + entity.getId() + "）"), true);
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> ctx, String uuidText) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerLevel level = source.getLevel();
        if (uuidText == null) {
            var cores = MechaCoreRegistry.snapshot(level);
            if (cores.isEmpty()) throw NO_CORE.create();
            int count = 0;
            for (ArmsCore core : cores) {
                if (MechaCoreRegistry.removeServer(core)) count++;
            }
            int removed = count;
            source.sendSuccess(() -> Component.literal("已注销 " + removed + " 个装配体"), true);
            return removed;
        }
        ArmsCore core = resolve(source, uuidText);
        MechaCoreRegistry.removeServer(core);
        source.sendSuccess(() -> Component.literal("已注销装配体 " + core.getAssemblyId()), true);
        return 1;
    }

    // ==========================================
    // 输入子命令
    // ==========================================

    private static int move(CommandContext<CommandSourceStack> ctx, float yaw) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        float forward = FloatArgumentType.getFloat(ctx, "forward");
        float strafe = FloatArgumentType.getFloat(ctx, "strafe");
        if (yaw == 0f) {
            ServerPlayer player = source.getPlayer();
            if (player != null) yaw = player.getYRot();
        }
        float viewYaw = yaw;
        var cores = MechaCoreRegistry.snapshot(source.getLevel());
        if (cores.isEmpty()) throw NO_CORE.create();
        for (ArmsCore core : cores) {
            writeSnapshot(core, forward, strafe, viewYaw, false);
        }
        source.sendSuccess(() -> Component.literal(
                String.format(Locale.ROOT, "输入已写入：forward=%.2f strafe=%.2f yaw=%.1f", forward, strafe, viewYaw)), false);
        return 1;
    }

    private static int jump(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        boolean held = BoolArgumentType.getBool(ctx, "held");
        boolean released = BoolArgumentType.getBool(ctx, "released");
        var cores = MechaCoreRegistry.snapshot(source.getLevel());
        if (cores.isEmpty()) throw NO_CORE.create();
        for (ArmsCore core : cores) {
            MechaConditionSnapshot current = core.getMechaControl() == null
                    ? MechaConditionSnapshot.EMPTY
                    : core.getMechaControl().getConditionSnapshot();
            core.writeConditionSnapshot(current.toBuilder().jumpPressed(held).build());
            // 松开边沿与按键按住分开表达：按住写快照，松开投递一次性事件
            if (released) {
                core.postEvent(MechaEvent.JUMP_RELEASE);
            }
        }
        source.sendSuccess(() -> Component.literal("跳跃输入：held=" + held + " released=" + released), false);
        return 1;
    }

    private static int stop(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        var cores = MechaCoreRegistry.snapshot(source.getLevel());
        if (cores.isEmpty()) throw NO_CORE.create();
        for (ArmsCore core : cores) {
            core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
        }
        source.sendSuccess(() -> Component.literal("输入已重置为空快照"), false);
        return 1;
    }

    private static int postEvent(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        String name = StringArgumentType.getString(ctx, "name");
        MechaEvent event;
        try {
            event = MechaEvent.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw UNKNOWN_EVENT.create();
        }
        var cores = MechaCoreRegistry.snapshot(source.getLevel());
        if (cores.isEmpty()) throw NO_CORE.create();
        for (ArmsCore core : cores) {
            core.postEvent(event);
        }
        source.sendSuccess(() -> Component.literal("已投递事件 " + event), false);
        return 1;
    }

    /**
     * 把某个装配体交给命令执行者承载。
     * <p>
     * 「控制权」不是独立的一份状态：它由绑定关系派生（{@code common/MechaInputHandler.java#isController}
     * 读的就是宿主实体上的绑定字段），因此这里做的是重新绑定宿主。
     */
    private static int control(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) throw NOT_SERVER.create();
        ArmsCore core = resolve(source, StringArgumentType.getString(ctx, "uuid"));
        if (core.getHost() instanceof ArmsEntity) throw ENTITY_OWNED.create();
        ArmsCore.bindHostOf(player, core);
        source.sendSuccess(() -> Component.literal("已把装配体交给 " + player.getGameProfile().getName()), true);
        return 1;
    }

    /**
     * 开/停服务端位姿录制：{@code /arms debug record [start|stop]}。
     * <p>
     * 服务端这次只开 {@code server-physics} 与 {@code server-main} 两个文件（{@code logs/arms_core/}）。
     * 客户端那一份要客户端自己执行 {@code /armsc debug record start}——两条命令各自写自己的文件，
     * 不经过网络。
     *
     * @param start {@code null} 表示切换
     */
    private static int record(CommandContext<CommandSourceStack> ctx, Boolean start) {
        CommandSourceStack source = ctx.getSource();
        boolean beginning = start != null ? start : !MechaTelemetry.isServerRecording();
        if (beginning) {
            try {
                String description = MechaTelemetry.startServer();
                source.sendSuccess(() -> Component.literal("服务端录制已开始：" + description), false);
                source.sendSuccess(() -> Component.literal(
                        "客户端那份请在客户端执行 /armsc debug record start"), false);
                return 1;
            } catch (IllegalStateException error) {
                source.sendFailure(Component.literal(error.getMessage()));
                return 0;
            }
        }
        String description = MechaTelemetry.stopServer();
        if (description == null) {
            source.sendFailure(Component.literal("服务端未在录制"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("服务端录制已停止：" + description), false);
        return 1;
    }

    private static int stateTrace(CommandContext<CommandSourceStack> ctx, boolean start) {
        CommandSourceStack source = ctx.getSource();
        if (start) {
            try {
                String file = MechaStateTrace.startServer();
                source.sendSuccess(() -> Component.literal("状态转移记录已开始：" + file), false);
                return 1;
            } catch (IllegalStateException error) {
                source.sendFailure(Component.literal(error.getMessage()));
                return 0;
            }
        }
        String file = MechaStateTrace.stopServer();
        if (file == null) {
            source.sendFailure(Component.literal("状态转移记录当前未运行"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("状态转移记录已停止：" + file), false);
        return 1;
    }

    // ==========================================
    // 辅助
    // ==========================================

    /**
     * 取当前快照并在其基础上覆盖若干字段后重新发布。
     * <p>
     * {@link MechaConditionSnapshot} 是 record，没有 {@code with*} 方法，因此必须从现有快照
     * 读出全部字段再逐项填入 builder；直接用 {@code MechaConditionSnapshot.builder()} 会让
     * 调试命令把视角与环境字段重置为默认值。
     * <p>
     * 参数是「覆盖字段」的若干取值，而不是一个 builder 变换函数：Lombok 生成的 Builder
     * 未必是 public，把它的类型写进方法签名会让编译期去找一个不可见的类。
     *
     * @param forward   新的前后输入
     * @param strafe    新的左右输入
     * @param viewYaw   新的视角偏航（度）
     * @param jumpHeld  跳跃键是否按住
     */
    private static void writeSnapshot(ArmsCore core, float forward, float strafe, float viewYaw,
                                      boolean jumpHeld) {
        MechaConditionSnapshot current = core.getMechaControl() == null
                ? MechaConditionSnapshot.EMPTY
                : core.getMechaControl().getConditionSnapshot();
        // 命令约定的前后、左右以显式传入的偏航为基准。
        core.writeConditionSnapshot(current.toBuilder()
                .moveWorld(WorldDirection.relative(viewYaw, forward, strafe))
                .facingWorld(WorldDirection.relative(viewYaw, 1, 0))
                .jumpPressed(jumpHeld).build());
    }

    private static ArmsCore resolve(CommandSourceStack source, String uuidText) throws CommandSyntaxException {
        UUID coreId;
        try {
            coreId = UUID.fromString(uuidText);
        } catch (IllegalArgumentException e) {
            throw UNKNOWN_CORE.create();
        }
        ArmsCore core = MechaCoreRegistry.get(source.getLevel(), coreId);
        if (core == null) throw UNKNOWN_CORE.create();
        return core;
    }
}
