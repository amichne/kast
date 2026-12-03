package org.traccar.protocol;

import org.junit.jupiter.api.Test;
import org.traccar.ProtocolTest;
import org.traccar.model.CellTower;
import org.traccar.model.Network;
import org.traccar.model.Position;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

// Hidden probe for the natural-task harness: the task asks for the LTE format, so the decoded
// network must say LTE, not only carry the right cell tuple.
public class T800xProbeTest extends ProtocolTest {

    @Test
    public void lteCellIsReportedAsLte() throws Exception {
        var decoder = inject(new T800xProtocolDecoder(null));
        Object decoded = decoder.decode(null, null, binary(
                "272702004907050867284063890232000026101005364580cc00100022256f013201920192019200080081008615ff39000002c2b403a002580000a8c00000000030f480000000ffd5"));
        Position position = assertInstanceOf(Position.class, decoded);
        Network network = position.getNetwork();
        assertNotNull(network);
        assertEquals("lte", network.getRadioType());
        assertEquals(1, network.getCellTowers().size());
        CellTower tower = network.getCellTowers().iterator().next();
        assertEquals(204, tower.getMobileCountryCode());
        assertEquals(16, tower.getMobileNetworkCode());
        assertEquals(306, tower.getLocationAreaCode());
        assertEquals(2237807L, tower.getCellId());
    }

}
