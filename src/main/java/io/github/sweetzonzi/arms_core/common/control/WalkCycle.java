package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 一套装配在一个 WALK 动画片段中的原速步态，供相同素体共享。
 *
 * @param period 动画完整循环的时长（s）
 * @param naturalSpeed 各脚支撑期自然速度的算术平均值（m/s），用于估算播放倍率
 * @param feet 参与 WALK 的各脚轨迹，所有脚按同一组相位采样
 * @param events 装配加载时编排的接触与起摆组，按片段内相位排序
 */
public record WalkCycle(float period, float naturalSpeed, List<Foot> feet, List<EventGroup> events) {
    public WalkCycle {
        feet = List.copyOf(feet);
        events = List.copyOf(events);
    }

    public WalkCycle(float period, float naturalSpeed, List<Foot> feet) {
        this(period, naturalSpeed, feet, groupEvents(feet));
    }

    /** 序号是该腿在本片段内按触地相位排列的支撑窗下标，跨零的起摆仍指向同一窗。 */
    public record Event(String hip, int window, float phase) {}

    public record EventGroup(boolean landing, float phase, List<Event> members) {
        public EventGroup {
            members = List.copyOf(members);
        }
    }

    private static List<EventGroup> groupEvents(List<Foot> feet) {
        var land = new ArrayList<Event>();
        var lift = new ArrayList<Event>();
        int resolution = 0;
        for (var foot : feet) {
            resolution = Math.max(resolution, foot.samples.size());
            for (int i = 0; i < foot.contacts.size(); i++) {
                var contact = foot.contacts.get(i);
                land.add(new Event(foot.hip, i, contact.landingPhase()));
                lift.add(new Event(foot.hip, i, contact.liftOffPhase()));
            }
        }
        var groups = new ArrayList<EventGroup>();
        float tolerance = resolution > 0 ? 1f / resolution : 0f;
        group(groups, land, true, tolerance);
        group(groups, lift, false, tolerance);
        groups.sort(Comparator.comparingDouble(EventGroup::phase));
        return groups;
    }

    /** 从最大空隙切开圆环。与组首比较，防止相邻样本连锁合并成一大组。 */
    private static void group(List<EventGroup> result, List<Event> events, boolean landing, float tolerance) {
        int n = events.size();
        if (n == 0) return;
        events.sort(Comparator.comparingDouble(Event::phase).thenComparing(Event::hip));
        int start = 0;
        float gap = 1f + events.getFirst().phase - events.getLast().phase;
        for (int i = 1; i < n; i++) {
            float delta = events.get(i).phase - events.get(i - 1).phase;
            if (delta > gap) {
                start = i;
                gap = delta;
            }
        }
        for (int i = start; i < start + n;) {
            var members = new ArrayList<Event>();
            var first = events.get(i % n);
            i++;
            members.add(first);
            while (i < start + n) {
                var event = events.get(i % n);
                float delta = event.phase - first.phase;
                if ((delta < 0 ? delta + 1f : delta) > tolerance) break;
                members.add(event);
                i++;
            }
            result.add(new EventGroup(landing, first.phase, members));
        }
    }

    static final float MIN_RATE = 0.35f;
    static final float MAX_RATE = 2f;
    /** 超过该自然速度倍率时由步频与步幅按 √excess 共同分担超速，避免短步幅侧移片段步频过快。 */
    static final float OVERSPEED_SPLIT_RATIO = 1.25f;
    /** 惯性减速（DRIFT）时开始收缩步幅的速度比阈值（相对自然速度），高于该值保持满步幅平滑衔接。 */
    static final float DRIFT_STRIDE_REFERENCE = 0.75f;
    /** 超速时允许步幅与步频共同分担的放大上限，缓解短步幅侧移片段的高频小碎步且保持不滑步。 */
    static final float MAX_STRIDE_SCALE = 1.50f;

    /**
     * @param groundSpeed 相对支撑面的平滑水平速率（m/s）
     * @return 原片播放倍率。低速顶墙时保持踏步，超速时与步幅共同分担，限制最高步频。
     */
    public float playbackRate(double groundSpeed) {
        return playbackRate(groundSpeed, true);
    }

    /**
     * @param groundSpeed 相对支撑面的平滑水平速率（m/s）
     * @param activeMove  是否有主动移动输入；有输入低速保留 {@link #MIN_RATE} 踏步，
     *                    松键减速（{@code DRIFT}）允许倍率随实速降至 0 定格步相；
     *                    超速（{@code > 1.25 × naturalSpeed}）时与 {@link #strideScale} 按平方根共同分担
     */
    public float playbackRate(double groundSpeed, boolean activeMove) {
        if (!Double.isFinite(groundSpeed) || groundSpeed < 0 || !Float.isFinite(naturalSpeed)
                || naturalSpeed <= 0f) return 1f;
        float ratio = (float) (groundSpeed / naturalSpeed);
        if (ratio <= OVERSPEED_SPLIT_RATIO) {
            return activeMove ? Math.max(MIN_RATE, ratio) : ratio;
        }
        float stride = overspeedStride(ratio);
        return Math.min(MAX_RATE, ratio / stride);
    }

    /**
     * 与 {@link #playbackRate(double, boolean)} 配套的摆动步幅缩放系数（以静立 {@code restOffset} 为中心）。
     * <ul>
     *   <li>主动移动常规速度段（{@code 0.35 ~ 1.25 × naturalSpeed}）恒为 {@code 1.0}，完整保留美术原片步幅；</li>
     *   <li>主动低速起步或顶墙（{@code < 0.35 × naturalSpeed}）按 {@code ratio / MIN_RATE} 收缩向 0，
     *       满足 {@code walkRate × strideScale = ratio}，消除原地大步空蹬；</li>
     *   <li>松键减速（{@code DRIFT}）随速度低于 {@link #DRIFT_STRIDE_REFERENCE} 平滑收缩向 0，
     *       让半空摆动脚顺势收短落回身下；</li>
     *   <li>超速区间（{@code > 1.25 × naturalSpeed}）按 {@code √(ratio / 1.25)} 适度拉长步幅至上限 {@link #MAX_STRIDE_SCALE}，
     *       与步频共同分担高移速（特别是短步幅的侧移片段），保持 {@code rate × strideScale == ratio}。</li>
     * </ul>
     */
    public float strideScale(double groundSpeed, boolean activeMove) {
        if (!Double.isFinite(groundSpeed) || groundSpeed < 0 || !Float.isFinite(naturalSpeed)
                || naturalSpeed <= 0f) return 1f;
        float ratio = (float) (groundSpeed / naturalSpeed);
        if (!activeMove) {
            if (ratio > OVERSPEED_SPLIT_RATIO) return overspeedStride(ratio);
            return (float) Math.clamp(ratio / DRIFT_STRIDE_REFERENCE, 0.0, 1.0);
        }
        if (ratio < MIN_RATE) {
            return (float) Math.clamp(ratio / MIN_RATE, 0.0, 1.0);
        }
        if (ratio > OVERSPEED_SPLIT_RATIO) {
            return overspeedStride(ratio);
        }
        return 1f;
    }

    /**
     * 允许腾空时，控制器给出速度比 r，步频和步幅满足 rate × scale = r。
     * 在对数空间等分变化可使两项离原片的相对偏差（平方和）最小。
     * 倍率触限时让另一项接手，最终的世界行程始终来自实际速度。
     */
    float flightRate(double speed) {
        if (!Double.isFinite(speed) || speed < 0 || !(naturalSpeed > 0f) || !Float.isFinite(naturalSpeed)) return 1f;
        double ratio = speed / naturalSpeed;
        return (float) Math.clamp(Math.max(Math.sqrt(ratio), ratio / MAX_STRIDE_SCALE), MIN_RATE, MAX_RATE);
    }

    /** 给定实际播放倍率，计算可用的水平步幅。只改变足端相对髋的摆动，不改根速度。 */
    public float strideAtRate(double speed, float rate) {
        if (!Double.isFinite(speed) || speed < 0 || !(naturalSpeed > 0f) || !Float.isFinite(naturalSpeed)
                || !(rate > 0f) || !Float.isFinite(rate)) return 1f;
        return (float) Math.min(MAX_STRIDE_SCALE, speed / naturalSpeed / rate);
    }

    private static float overspeedStride(float ratio) {
        return Math.min(MAX_STRIDE_SCALE, (float) Math.sqrt(ratio / OVERSPEED_SPLIT_RATIO));
    }

    /** 按自然速度前进时，同一脚两次落地之间的行程（m）。 */
    public float stride() { return period * naturalSpeed; }

    /** 至少存在一帧全脚同时离开原片低位，且没有一条腿处在接触窗内。只在换片时查询。 */
    boolean hasFlightWindow() {
        if (feet.isEmpty()) return false;
        int n = feet.getFirst().samples.size();
        if (n == 0) return false;
        float[] low = new float[feet.size()];
        for (int j = 0; j < feet.size(); j++) {
            var samples = feet.get(j).samples;
            if (samples.size() != n) return false;
            low[j] = Float.POSITIVE_INFINITY;
            for (int i = 0; i < n; i++) low[j] = Math.min(low[j], samples.get(i).soleY);
        }
        for (int i = 0; i < n; i++) {
            float phase = (float) i / n;
            boolean clear = true;
            for (int j = 0; clear && j < feet.size(); j++) {
                var foot = feet.get(j);
                clear = foot.samples.get(i).soleY > low[j];
                for (int k = 0; clear && k < foot.contacts.size(); k++) {
                    clear = !Float.isFinite(foot.contacts.get(k).progress(phase));
                }
            }
            if (clear) return true;
        }
        return false;
    }

    /** 支撑窗下标指向摆动终点，起摆属于该腿的上一个支撑窗。 */
    EventGroup liftGroup(Foot foot, int window) {
        int previous = foot.previous(window);
        for (int i = 0; i < events.size(); i++) {
            var group = events.get(i);
            if (group.landing) continue;
            for (int j = 0; j < group.members.size(); j++) {
                var event = group.members.get(j);
                if (event.window == previous && event.hip.equals(foot.hip)) return group;
            }
        }
        return null;
    }

    float landingInterval(Foot foot) {
        return landingInterval(foot, foot.contacts.indexOf(foot.stance));
    }

    /** 同步落脚共用同一个时间窗。 */
    float landingInterval(Foot foot, int window) {
        float phase = foot.contacts.get(window).landingPhase();
        float gap = 1f;
        for (int i = 0; i < events.size(); i++) {
            var group = events.get(i);
            if (!group.landing) continue;
            for (int j = 0; j < group.members.size(); j++) {
                var event = group.members.get(j);
                if (event.hip.equals(foot.hip) && event.window == window) {
                    phase = group.phase;
                    break;
                }
            }
        }
        for (int i = 0; i < events.size(); i++) {
            var group = events.get(i);
            if (group.landing && phase != group.phase) gap = Math.min(gap, wrap(phase - group.phase));
        }
        return gap;
    }

    static float wrap(double phase) {
        return (float) (phase - Math.floor(phase));
    }

    /** 按髋部挂点名查单脚轨迹，未匹配时返回空。 */
    public @Nullable Foot foot(String hip) {
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            if (foot.hip().equals(hip)) return foot;
        }
        return null;
    }

    /**
     * 一只脚的完整轨迹和从中推断的支撑期。
     *
     * @param hip 连接该腿的髋部挂点名，用于匹配装配中的腿
     * @param stance 低位回撤段，提供候选落地、离地相位和这只脚的自然速度
     * @param contacts 按触地相位排序的全部支撑窗，stance 是自然速度估计用的主窗口
     * @param poseReach 本腿原片中髋到末端的最大距离（m）
     * @param maxStrideScale 由该腿原片触地与离地几何允许的步幅放大上限
     * @param samples 按时间排列的足端样本，第 i 点相位为 {@code i / samples.size()}，不重复末帧
     */
    public record Foot(String hip, Stance stance, List<Sample> samples, List<Stance> contacts,
                       float maxStrideScale, float poseReach) {
        public Foot(String hip, Stance stance, List<Sample> samples, List<Stance> contacts) {
            this(hip, stance, samples, contacts, MAX_STRIDE_SCALE, Float.POSITIVE_INFINITY);
        }

        public Foot {
            samples = List.copyOf(samples);
            contacts = List.copyOf(contacts);
        }

        public Foot(String hip, Stance stance, List<Sample> samples) {
            this(hip, stance, samples, List.of(stance));
        }

        int previous(int window) { return window == 0 ? contacts.size() - 1 : window - 1; }

        int next(int window) { return window + 1 == contacts.size() ? 0 : window + 1; }

        float swing(int window) {
            return wrap(contacts.get(window).landingPhase() - contacts.get(previous(window)).liftOffPhase());
        }

        float interval(int window) {
            if (contacts.size() == 1) return 1f;
            return wrap(contacts.get(next(window)).landingPhase() - contacts.get(window).landingPhase());
        }

        /** 按归一化摆动进度重采样原片净空，消掉两端残余的触地误差。 */
        float lift(float u) {
            return lift(contacts.indexOf(stance), u);
        }

        float lift(int window, float u) {
            if (samples.isEmpty() || !(u > 0f && u < 1f)) return 0f;
            float start = contacts.get(previous(window)).liftOffPhase();
            float span = swing(window);
            float baseline = (1f - u) * clearance(start) + u * clearance(contacts.get(window).landingPhase());
            return Math.max(0f, clearance(start + u * span) - baseline);
        }

        private float clearance(float phase) {
            int n = samples.size();
            float t = phase * n;
            int i = (int) t;
            float a = samples.get(i % n).clearance();
            return a + (t - i) * (samples.get((i + 1) % n).clearance() - a);
        }
    }

    /**
     * IK 末端位置以根质心为原点，已计入根动画旋转，未计入机体偏航。
     * 普通足跟踪足底参考点，轮足跟踪轮心。
     *
     * @param x 末端横向位置（m），向右为正
     * @param y 末端竖向位置（m），向上为正
     * @param z 末端纵向位置（m），向后为正
     * @param soleY 支撑几何在根质心系的最低点（m），保留所有脚同时抬高的信息
     * @param clearance 本脚支撑形状最低点相对于同帧最低脚底的净空（m）
     */
    public record Sample(float x, float y, float z, float clearance, float soleY) {
        public Sample(float x, float y, float z, float clearance) {
            this(x, y, z, clearance, y);
        }

        public Sample(float x, float y, float z) {
            this(x, y, z, 0f);
        }
    }
}
