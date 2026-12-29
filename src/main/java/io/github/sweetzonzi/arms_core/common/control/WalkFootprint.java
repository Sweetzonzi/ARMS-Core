package io.github.sweetzonzi.arms_core.common.control;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;

/** 位于世界坐标的脚底位置。秒数从采样物理步算起，支撑为零。 */
public record WalkFootprint(int leg, Kind kind, double x, double y, double z, float yaw, float seconds, float length) {
    public enum Kind { SUPPORT, ACTIVE, FORECAST }
    public static final int MAX_MARKS = 64;
    private static final int LOOKAHEAD = 4;

    /** 只在请求调试快照的物理步执行。真实状态和虚拟换脚分开，未命中的踏面不生成足印。 */
    static List<WalkFootprint> capture(FootGaitCoordinator live, List<FootInput> inputs) {
        var marks = new ArrayList<WalkFootprint>();
        int count = Math.min(inputs.size(), MAX_MARKS - LOOKAHEAD);
        var preview = new FootGaitCoordinator();
        var feet = new ArrayList<FootInput>(count);
        float[] next = new float[count];
        int[] windows = new int[count];
        double[] landings = new double[count];
        Arrays.fill(next, Float.POSITIVE_INFINITY);
        float ready = 0f;
        int previous = live.lastSwungIndex();
        var motion = live.plan;
        for (int i = 0; i < count; i++) {
            var source = inputs.get(i);
            var in = new FootInput();
            feet.add(in);
            var st = live.state(i);
            var copy = preview.state(i);
            if (!source.available || st.mode == Mode.INACTIVE) continue;
            boolean active = st.mode == Mode.SWINGING;
            float time = active ? st.remaining() : 0f;
            var mark = active
                    ? landing(i, Kind.ACTIVE, st, time, source.chainLength)
                    : new WalkFootprint(i, Kind.SUPPORT, st.targetX, st.targetGroundY, st.targetZ,
                            st.plantedYaw, 0f, source.chainLength);
            marks.add(mark);
            if (active && time >= ready) {
                ready = time;
                previous = i;
            }
            if (!source.hasRestOffset) continue;
            in.available = in.hasRestOffset = true;
            in.hip = source.hip;
            in.tipAboveSole = source.tipAboveSole;
            in.halfWidth = source.halfWidth;
            in.missingTread = source.missingTread;
            in.chainLength = source.chainLength;
            in.proximalReach = source.proximalReach;
            in.ankleX = source.ankleX;
            in.ankleY = source.ankleY;
            in.ankleZ = source.ankleZ;
            in.restOffsetX = source.restOffsetX;
            in.restOffsetZ = source.restOffsetZ;
            in.surfaceSampler = source.surfaceSampler;
            plantAt(copy, mark.x, mark.y, mark.z, in.tipAboveSole, mark.yaw);
            copy.needsSettle = st.needsSettle;
            var track = motion.track(in);
            if (motion.travelling() && track != null) {
                var s = live.scheduler.slot(i);
                if (s.foot == null) continue;
                windows[i] = s.window;
                landings[i] = s.landing - live.scheduler.clock();
                next[i] = nextLift(motion, track, s.window, landings[i], motion.phaseAdvance(time));
            }
        }

        // 行进按下一次起摆事件跳时，原地转身在前一脚着地后重新选腿。两者都按实际触地时间排序。
        WalkCycle.EventGroup group = null;
        float groupStart = -1f;
        int step = 0;
        for (int attempt = 0; attempt < LOOKAHEAD * count && marks.size() < MAX_MARKS; attempt++) {
            int leg = -1;
            if (motion.travelling()) {
                for (int i = 0; i < count; i++) {
                    if (Float.isFinite(next[i]) && (leg < 0 || next[i] < next[leg])) leg = i;
                }
                if (leg < 0) break;
                // 变速时相邻周期的秒数不同。事件按展开相位递增，逐次反查起摆时间。
                var track = motion.track(feet.get(leg));
                var candidate = motion.cycle().liftGroup(track, windows[leg]);
                if (group == null || candidate != group || next[leg] - groupStart >= 0.5f) {
                    if (step++ >= LOOKAHEAD) break;
                    groupStart = next[leg];
                    group = candidate;
                }
                ready = motion.seconds(groupStart);
                motion.projectInto(preview.plan, ready);
                projectFoot(motion, preview.plan, inputs.get(leg), feet.get(leg), ready);
            } else {
                if (step++ >= LOOKAHEAD) break;
                leg = pivotAt(motion, preview, inputs, feet, ready, previous);
                if (leg < 0) {
                    // 落稳后可能还要等机体转出容差。只在换脚条件上二分，不逐帧跑 IK 或探地。
                    float lo = ready, hi = ready + preview.plan.pivotWindow();
                    if (!(hi > lo) || pivotAt(motion, preview, inputs, feet, hi, previous) < 0) break;
                    while (hi - lo > motion.stepSeconds) {
                        float mid = (lo + hi) * 0.5f;
                        if (mid == lo || mid == hi) break;
                        if (pivotAt(motion, preview, inputs, feet, mid, previous) < 0) lo = mid;
                        else hi = mid;
                    }
                    ready = hi;
                    leg = pivotAt(motion, preview, inputs, feet, ready, previous);
                    if (leg < 0) break;
                }
            }
            var in = feet.get(leg);
            var st = preview.state(leg);
            var track = motion.track(in);
            boolean valid = motion.travelling()
                    ? preview.prepareStep(in, st, (float) st.targetGroundY, windows[leg],
                    (float) landings[leg] - groupStart)
                    : preview.prepareStep(in, st, (float) st.targetGroundY);
            if (!valid) {
                if (!motion.travelling()) break;
                next[leg] = Float.POSITIVE_INFINITY;
                continue;
            }
            float arrival = ready + st.duration;
            marks.add(landing(leg, Kind.FORECAST, st, arrival, in.chainLength));
            plantAt(st, st.endX, st.endGroundY, st.endZ, in.tipAboveSole, st.targetYaw);
            if (motion.travelling()) {
                landings[leg] += track.interval(windows[leg]);
                windows[leg] = track.next(windows[leg]);
                next[leg] = nextLift(motion, track, windows[leg], landings[leg], motion.phaseAdvance(arrival));
            } else {
                previous = leg;
                ready = arrival;
                for (int i = 0; i < count; i++) preview.state(i).needsSettle = i != leg;
            }
        }
        marks.sort(Comparator.comparingDouble(WalkFootprint::seconds));
        return List.copyOf(marks);
    }

    private static float nextLift(WalkStepPlan plan, WalkCycle.Foot foot,
                                  int window, double landing, float free) {
        float start = (float) landing - plan.swingSpan(foot, window);
        return Math.max(free, start);
    }

    private static int pivotAt(WalkStepPlan motion, FootGaitCoordinator preview, List<FootInput> inputs,
                               List<FootInput> feet, float time, int previous) {
        motion.projectInto(preview.plan, time);
        for (int i = 0; i < feet.size(); i++) {
            if (feet.get(i).available) projectFoot(motion, preview.plan, inputs.get(i), feet.get(i), time);
        }
        return preview.nextPivot(feet, previous);
    }

    private static WalkFootprint landing(int i, Kind kind, FootState st, float time, float length) {
        return new WalkFootprint(i, kind, st.endX, st.endGroundY, st.endZ, st.targetYaw, time, length);
    }

    private static void projectFoot(WalkStepPlan now, WalkStepPlan at, FootInput source, FootInput in, float time) {
        double sin = Math.sin(at.yaw - now.yaw), cos = Math.cos(at.yaw - now.yaw);
        double x = source.hipX - now.rootX, z = source.hipZ - now.rootZ;
        in.hipX = at.rootX + cos * x - sin * z;
        in.hipZ = at.rootZ + sin * x + cos * z;
        in.hipY = source.hipY;
        in.rootY = source.rootY;
        in.restX = at.rootX - Math.cos(at.yaw) * in.restOffsetX + Math.sin(at.yaw) * in.restOffsetZ;
        in.restZ = at.rootZ - Math.sin(at.yaw) * in.restOffsetX - Math.cos(at.yaw) * in.restOffsetZ;
        if (source.landingSampler != null) {
            in.landingSampler = (cx, cz, dt, yaw) -> source.landingSampler.sample(cx, cz, time + dt, yaw);
        }
    }
}
