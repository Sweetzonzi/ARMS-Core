package io.github.sweetzonzi.arms_core.common.part;

import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.PartCreationContext;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import lombok.Getter;
import net.minecraft.world.level.Level;

import java.util.UUID;

/** 身体部件，持有由 ArmsCore 统一入世的子结构。 */
public final class BodyPart extends AbstractPart<BodyPartType> {
    public static final PartCreationContext CONTEXT = new PartCreationContext(false);
    /** 结构资源是否已经释放；部件受损摧毁由 MM 的耐久判据负责。 */
    @Getter
    private boolean disposed;
    @Getter
    private final MechaMolangContext mechaMolangContext;

    /** 新建部件，身份独立，结构定义由同端实例共享。 */
    public BodyPart(BodyPartType type, String variant, Level level) {
        super(type, variant, level, UUID.randomUUID(), type.getRegistryKey().toLanguageKey(), CONTEXT);
        mechaMolangContext = new MechaMolangContext(this);
        bindMolangContext(mechaMolangContext);
        initializeStructure();
    }

    /** 从保存数据恢复部件，完整结构检查先于刚体分配。 */
    public BodyPart(BodyPartType type, BodyPartData data, Level level, PartRestoreMode mode) {
        super(type, data.variant, level, UUID.fromString(data.uuid), data.name, CONTEXT);
        mechaMolangContext = new MechaMolangContext(this);
        bindMolangContext(mechaMolangContext);
        if (!variant.subParts.keySet().equals(data.subParts.keySet())) {
            throw new IllegalArgumentException("保存数据必须包含身体定义的完整子结构");
        }
        initializeStructure();
        try {
            // 使用公共完整／骨架恢复策略，避免维护第二套子结构恢复逻辑。
            restoreState(data, mode);
        } catch (RuntimeException | Error failure) {
            abortConstruction();
            throw failure;
        }
    }

    @Override public BodyPartData save() { return new BodyPartData(this); }
    @Override public boolean permitsSubsystemWork() { return !disposed && !isDestroyed(); }
    @Override public float durabilityLimitRatio() { return 1f; }
    @Override public float repairLimitRatio() { return 1f; }
    @Override public boolean permitsRepair() { return false; }
    @Override public float assemblyDamage(float amount, float remaining, boolean destroyed) { return amount; }

    /** 身体循环片段由整机表现图和部件控制器选播。客户端只发布姿态，避免 MM 自动叠播所有循环片段。 */
    @Override public void onTick() {
        if (level.isClientSide()) animController.tick();
        else super.onTick();
    }

    /** 同步核心状态时保持部件身份和刚体实例，拒绝借快照更换定义。 */
    public void applySavedState(BodyPartData data) {
        if (!uuid.toString().equals(data.uuid) || !type.getRegistryKey().equals(data.registryKey)
                || !variantName.equals(data.variant) || !subParts.keySet().equals(data.subParts.keySet())) {
            throw new IllegalArgumentException("核心快照的身份、定义或结构不一致");
        }
        // 公共恢复器处理纹理、耐久与子结构；名称由部件自身维护。
        restoreState(data, PartRestoreMode.FULL_STATE);
        name = data.name;
    }

    /** 幂等释放子结构，同时清除未入世刚体的宿主引用。 */
    @Override public void destroy() {
        if (disposed) return;
        super.destroy();
        // 公共刚体销毁路径只在入世分支清理 owner，这里补齐占位身体的分支。
        subParts.values().forEach(child -> PhysicsBodyExtensionKt.setOwner(child.body, null));
        disposed = true;
    }

    @Override public void addToLevel() {
        throw new UnsupportedOperationException("身体部件必须由 ArmsCore 批量加入物理空间");
    }
}
