package com.cafeservices.printgateway;

import android.content.Context;

/**
 * The printer, whichever way it is connected.
 *
 * Everything that prints - a sale, the test page - goes through here, so the
 * choice of Bluetooth or USB is made in one place, from the Interface setting.
 */
public final class Printer {

    private Printer() {
    }

    /** @return null on success, or a short reason to show and log */
    public static String send(Context context, byte[] payload) {
        return Settings.usb()
                ? UsbPrinter.send(context, payload)
                : BluetoothPrinter.send(context, payload);
    }

    /**
     * Let go of both links. Called when the interface changes, so the printer
     * no longer chosen is not left held open - a Bluetooth printer will not
     * take a second connection while the gateway keeps the first.
     */
    public static void dropAll() {
        BluetoothPrinter.drop();
        UsbPrinter.drop();
    }
}
