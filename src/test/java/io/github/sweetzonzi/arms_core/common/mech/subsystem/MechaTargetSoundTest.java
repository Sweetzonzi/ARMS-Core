package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.SeatSubsystemStaticAttr;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MechaTargetSoundTest {
    /** 测试主线程核对中枢与座椅的默认提示音，提示音配置不赋予传感器能力。 */
    @Test
    void defaultsMatchSeatsWithoutEnablingTargeting() {
        var seat = SeatSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();
        var controller = decode("{}");
        assertEquals(seat.sounds, controller.getSounds());
        assertEquals(seat.sounds, decode("{\"sounds\":{}}").getSounds());
        assertNull(controller.getTargeting());
    }

    /** 测试主线程核对机体的传感器、生命周期音效和单独覆盖的提示音能一起往返编解码。 */
    @Test
    void preservesIndependentCuesAlongsideTargetingAndLifecycleSounds() {
        var controller = decode("""
                {"targeting":{"search_range":32,"identify_range":16,"lock_range":24},
                 "sounds":{"on_activate":{"sound_id":"probe:start","range":8},"target_locked":"probe:lock"}}
                """);
        var encoded = MechaControllerSubsystemStaticAttr.CODEC.codec().encodeStart(JsonOps.INSTANCE, controller).getOrThrow();
        assertEquals("probe:lock", encoded.getAsJsonObject().getAsJsonObject("sounds").get("target_locked").getAsString());
        var copy = decode(encoded.toString());
        var defaults = decode("{}").getSounds();
        assertTrue(copy.getTargeting().canLock());
        assertEquals(ResourceLocation.parse("probe:start"), copy.getSoundAttr().onActivated().getLocation());
        assertEquals(8f, copy.getSoundAttr().onActivated().getRange(1f));
        assertEquals(ResourceLocation.parse("probe:lock"), copy.getSounds().targetLocked());
        assertEquals(defaults.targetLost(), copy.getSounds().targetLost());
        var muted = decode("{\"sounds\":{\"target_lost\":\"minecraft:intentionally_empty\"}}").getSounds();
        assertEquals(defaults.targetLocked(), muted.targetLocked());
        assertEquals(ResourceLocation.parse("minecraft:intentionally_empty"), muted.targetLost());
    }

    /** 测试主线程验证锁定提示音仅接受资源 ID 字符串。 */
    @Test
    void rejectsSpatialSoundObjectForLocalCue() {
        assertTrue(MechaControllerSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"sounds":{"target_locked":{"sound_id":"probe:lock"}}}
                """)).isError());
    }

    /**
     * 测试主线程解码机娘中枢的静态配置。
     *
     * @param json 型号 JSON
     * @return 中枢静态属性，解码失败时抛出异常
     */
    private static MechaControllerSubsystemStaticAttr decode(String json) {
        return MechaControllerSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }
}
