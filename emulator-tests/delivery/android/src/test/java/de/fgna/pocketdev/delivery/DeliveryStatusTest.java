package de.fgna.pocketdev.delivery;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class DeliveryStatusTest {
    @Test public void showsTheExpectedDelivery() {
        assertEquals("Previous delivery", DeliveryStatus.message());
    }
}
