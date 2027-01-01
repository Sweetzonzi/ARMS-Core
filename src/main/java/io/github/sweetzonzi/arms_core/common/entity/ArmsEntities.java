package io.github.sweetzonzi.arms_core.common.entity;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyData;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** {@link ArmsEntity} 的注册与属性表。它保存于世界并接受原版伤害，不是只存在于内存的代理。 */
public final class ArmsEntities {
    private static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, ARMS.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<ArmsEntity>> ARMS_ENTITY =
            ENTITY_TYPES.register("arms_entity", () -> EntityType.Builder
                    .<ArmsEntity>of(ArmsEntity::new, MobCategory.MISC)
                    .sized(MechaBodyPreset.RADIUS * 2f, MechaBodyPreset.BODY_HEIGHT)
                    .eyeHeight(1.62f)
                    .clientTrackingRange(16)
                    .updateInterval(1)
                    .setShouldReceiveVelocityUpdates(false)
                    .build("arms_entity"));

    private static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
            DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, ARMS.MOD_ID);

    /** 两类宿主共用的服务端附件。无机体时附件缺席，查询使用 getExistingDataOrNull。 */
    public static final DeferredHolder<AttachmentType<?>, AttachmentType<ArmsBodyData>> ARMS_BODY =
            ATTACHMENTS.register("arms_body", () -> AttachmentType.<ArmsBodyData>builder(() -> {
                throw new IllegalStateException("机体附件须由宿主绑定或存档提供");
            }).serialize(ArmsBodyData.DISK_CODEC).build());

    private ArmsEntities() {
    }

    /**
     * 模组加载线程注册宿主实体及其身体附件。
     * @param bus 模组事件总线
     */
    public static void register(IEventBus bus) {
        ENTITY_TYPES.register(bus);
        ATTACHMENTS.register(bus);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return LivingEntity.createLivingAttributes()
                .add(Attributes.MAX_HEALTH, 500.0)
                .add(Attributes.MOVEMENT_SPEED, 0.0)
                .add(Attributes.STEP_HEIGHT, 0.0)
                .add(Attributes.GRAVITY, 0.0)
                .add(Attributes.FALL_DAMAGE_MULTIPLIER, 0.0);
    }

    public static void onAttributeCreation(EntityAttributeCreationEvent event) {
        event.put(ARMS_ENTITY.get(), createAttributes().build());
    }
}
