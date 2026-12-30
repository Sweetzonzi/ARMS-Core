package io.github.sweetzonzi.arms_core.common.control;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import org.junit.jupiter.api.Test;

import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ThrusterRulesTest {
    @Test void auxiliaryModesDoNotGrantDriveOrSuppressLegacyLegs() {
        var codec = LocomotionAttr.FIELDS.codec();
        var input = JsonParser.parseString("""
                {"locomotion":{"thrusters":{"dodge":{"left":0.5}},
                    "walk":{"thrusters":{"sprint":{"left":"q.is_on_ground()"}}},
                    "drive":{"thrusters":{"dodge":{}}},
                    "hover":{"thrusters":{"default":{"left":1}}}}}
                """);
        var attr = codec.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertFalse(attr.isEmpty());
        assertFalse(attr.hasDrive());
        assertEquals(0, attr.mask());
        assertTrue(attr.walk().isEmpty());
        assertTrue(attr.drive().isEmpty());
        assertTrue(attr.hover().isEmpty());
        assertTrue(attr.rules(LocomotionMode.DRIVE).actions().get("dodge").isEmpty());
        assertEquals(.5, attr.thrusters().actions().get("dodge").get("left").left().orElseThrow());
        assertEquals(attr, codec.parse(JsonOps.INSTANCE, codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow()).getOrThrow());
    }

    @Test void mixedDriveAndThrusterBlocksKeepTheirOwnValidation() {
        var codec = LocomotionAttr.FIELDS.codec();
        var data = JsonParser.parseString("""
                {"locomotion":{"walk":{"jog_speed":3,"thrusters":{"sprint":{"jet":0.5}}}}}
                """).getAsJsonObject();
        var walk = data.getAsJsonObject("locomotion").getAsJsonObject("walk");
        var attr = codec.parse(JsonOps.INSTANCE, data).getOrThrow();
        assertEquals(LocomotionMode.WALK.bit(), attr.mask());
        assertEquals(3, attr.walk().get().leg().jogSpeed());
        assertEquals(attr, codec.parse(JsonOps.INSTANCE, codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow()).getOrThrow());
        walk.addProperty("jog_speed", 0);
        assertTrue(codec.parse(JsonOps.INSTANCE, data).isError());
        walk.remove("jog_speed");
        walk.addProperty("max_force", 10);
        assertTrue(codec.parse(JsonOps.INSTANCE, data).isError());
        walk.remove("max_force");
        for (String bad : List.of("{\"bogus\":{}}", "{\"sprint\":{\"left\":\" \"}}", "{}")) {
            walk.add("thrusters", JsonParser.parseString(bad));
            assertTrue(codec.parse(JsonOps.INSTANCE, data).isError());
        }
    }

    @Test void slideRequiresContactButNoLegSpeedAndCanAlsoBeAuxiliary() {
        var codec = LocomotionAttr.FIELDS.codec();
        var data = JsonParser.parseString("""
                {"locomotion":{"supports":{"pad":{"sub_part":"foot","hit_box":"base"}},
                   "slide":{"supports":["pad"],"thrusters":{"default":{"jet":0.6}}},
                   "push_off":{"vertical_impulse":10}}}
                """).getAsJsonObject();
        var loc = data.getAsJsonObject("locomotion");
        var attr = codec.parse(JsonOps.INSTANCE, data).getOrThrow();
        assertEquals(LocomotionMode.SLIDE.bit(), attr.mask());
        assertEquals(List.of("pad"), attr.slide().orElseThrow().supports());
        assertEquals(attr, codec.parse(JsonOps.INSTANCE, codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow()).getOrThrow());
        var slide = loc.getAsJsonObject("slide");
        slide.add("supports", JsonParser.parseString("[]"));
        assertTrue(codec.parse(JsonOps.INSTANCE, data).isError());
        slide.add("supports", JsonParser.parseString("[\"missing\"]"));
        assertTrue(codec.parse(JsonOps.INSTANCE, data).isError());
        slide.remove("supports");
        assertTrue(codec.parse(JsonOps.INSTANCE, data).isError());
        loc.remove("push_off");
        loc.remove("supports");
        var aux = codec.parse(JsonOps.INSTANCE, data).getOrThrow();
        assertFalse(aux.hasDrive());
        assertFalse(aux.isEmpty());
        assertEquals(0, aux.mask());
        assertTrue(aux.rules(LocomotionMode.SLIDE).actions().containsKey("default"));
    }

    @Test void flightGrantsItsOwnModeAndIsolatesJetLimits() {
        var codec = LocomotionAttr.FIELDS.codec();
        var input = JsonParser.parseString("""
                {"locomotion":{"flight":{"thrusters":{"default":{"nozzle":0.7}}},
                               "hover":{"thrusters":{"default":{"nozzle":0.2}}}}}
                """);
        var attr = codec.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertEquals(LocomotionMode.FLIGHT.bit(), attr.mask());
        assertTrue(attr.hasDrive());
        assertEquals(.7, attr.rules(LocomotionMode.FLIGHT).actions().get("default").get("nozzle").left().orElseThrow());
        assertEquals(.2, attr.rules(LocomotionMode.HOVER).actions().get("default").get("nozzle").left().orElseThrow());
        assertEquals(attr, codec.parse(JsonOps.INSTANCE, codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow()).getOrThrow());
    }
}
