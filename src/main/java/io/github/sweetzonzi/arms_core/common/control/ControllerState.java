package io.github.sweetzonzi.arms_core.common.control;

/** 控制器在本物理步是否允许输出主动控制。 */
public enum ControllerState {
    /** 正常运行：逻辑、驱动与根约束伺服有效。 */
    ACTIVE,
    /** 失能：冻结逻辑与动作，停止主动出力并放开根约束。 */
    DISABLED
}
