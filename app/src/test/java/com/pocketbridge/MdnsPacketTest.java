package com.pocketbridge;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The pocketbridge.local mDNS packets: query recognition and response shape. */
public class MdnsPacketTest {

    private static byte[] query(String name, int type) {
        StringBuilder wire = new StringBuilder();
        byte[] header = new byte[12];
        header[0] = 0x12;
        header[1] = 0x34;
        header[5] = 1; // QDCOUNT=1
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(header, 0, header.length);
        for (String label : name.split("\\.")) {
            byte[] bytes = label.getBytes(StandardCharsets.UTF_8);
            out.write(bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0);
        out.write((type >>> 8) & 0xFF);
        out.write(type & 0xFF);
        out.write(0);
        out.write(1);
        return out.toByteArray();
    }

    @Test public void recognisesOurNameAndSubNames() {
        byte[] ours = query("pocketbridge.local", 1);
        assertTrue(MdnsResponder.isOurQuery(ours, ours.length));
        byte[] sub = query("www.pocketbridge.local", 1);
        assertTrue(MdnsResponder.isOurQuery(sub, sub.length));
        byte[] upper = query("PocketBridge.LOCAL", 1);
        assertTrue(MdnsResponder.isOurQuery(upper, upper.length));
    }

    @Test public void ignoresOtherNamesTypesAndResponses() {
        byte[] other = query("other.local", 1);
        assertFalse(MdnsResponder.isOurQuery(other, other.length));
        byte[] aaaa = query("pocketbridge.local", 28);
        assertFalse(MdnsResponder.isOurQuery(aaaa, aaaa.length));
        byte[] response = query("pocketbridge.local", 1);
        response[2] = (byte) 0x84; // QR bit: a response, not a query
        assertFalse(MdnsResponder.isOurQuery(response, response.length));
        assertFalse(MdnsResponder.isOurQuery(new byte[4], 4));
        assertFalse(MdnsResponder.isOurQuery(null, 0));
    }

    @Test public void buildsAnAnswerWithOurAddress() {
        byte[] question = query("pocketbridge.local", 1);
        byte[] answer = MdnsResponder.buildResponse(question, question.length, "192.168.43.7");
        assertNotNull(answer);
        assertEquals((byte) 0x12, answer[0]);
        assertEquals((byte) 0x34, answer[1]);
        assertEquals(0x84, answer[2] & 0xFF);
        assertEquals(1, answer[5]);   // QDCOUNT low byte
        assertEquals(1, answer[7]);   // ANCOUNT low byte
        int at = answer.length - 16;
        assertEquals((byte) 0xC0, answer[at]);
        assertEquals(0x0C, answer[at + 1]);
        assertEquals(0, answer[at + 2]);
        assertEquals(1, answer[at + 3]); // TYPE A
        assertArrayEquals(new byte[]{(byte) 192, (byte) 168, 43, 7},
                new byte[]{answer[at + 12], answer[at + 13], answer[at + 14], answer[at + 15]});
        assertNull(MdnsResponder.buildResponse(question, question.length, "not-an-ip"));
        assertNull(MdnsResponder.buildResponse(question, question.length, null));
    }
}
