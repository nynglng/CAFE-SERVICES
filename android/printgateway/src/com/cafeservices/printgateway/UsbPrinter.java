package com.cafeservices.printgateway;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Sends the finished print down a USB cable instead of over Bluetooth.
 *
 * Some cafes plug the printer straight into the till with an OTG cable. Such a
 * printer is a standard USB printer-class device (class 7): it takes the same
 * ESC/POS bytes the Bluetooth one does, written to its bulk OUT endpoint, and
 * Android talks to it with no driver at all.
 *
 * Three things differ from Bluetooth:
 *
 * - Android asks before an app may use a USB device. UsbAttachActivity and the
 *   device filter in the manifest are what let the operator answer "always"
 *   once, so a replug or a reboot does not need anyone at the counter.
 * - USB has flow control of its own: a busy printer makes the write wait
 *   rather than drop bytes, so there is no pause between chunks.
 * - Only one app can hold the printer. Loyverse must print to the gateway, not
 *   to this printer, or the two will take turns failing.
 *
 * As with BluetoothPrinter, whatever goes wrong here is logged, and never
 * costs the sale: the codes are issued before this runs.
 */
public final class UsbPrinter {

    static final String ACTION_PERMISSION = "com.cafeservices.printgateway.USB_PERMISSION";

    /** Bytes per bulk transfer. Android capped a transfer at 16K before API 28. */
    private static final int CHUNK = 4096;

    /** How long one chunk may wait on a printer that is busy or out of paper. */
    private static final int TIMEOUT_MS = 5000;

    /** The open link to the printer, kept between prints as Bluetooth's is. */
    private static UsbDeviceConnection connection;
    private static UsbInterface claimed;
    private static UsbEndpoint endpoint;
    private static String connectedTo = "";
    private static final Object LOCK = new Object();

    private UsbPrinter() {
    }

    /** A printer that is plugged in right now. */
    public static final class Device {
        public final String name;
        public final String id;
        final UsbDevice usb;

        Device(String name, String id, UsbDevice usb) {
            this.name = name;
            this.id = id;
            this.usb = usb;
        }

        @Override
        public String toString() {
            return name + "  (" + id + ")";
        }
    }

    static UsbManager manager(Context context) {
        return (UsbManager) context.getApplicationContext()
                .getSystemService(Context.USB_SERVICE);
    }

    /** Every printer-class device plugged in. */
    public static List<Device> attached(Context context) {
        List<Device> out = new ArrayList<Device>();
        UsbManager manager = manager(context);
        if (manager == null) {
            return out;
        }
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (printerInterface(device) != null) {
                out.add(new Device(nameOf(device), idOf(device), device));
            }
        }
        return out;
    }

    /** "0483:5743" - vendor and product, which stay the same across a replug. */
    static String idOf(UsbDevice device) {
        return String.format(Locale.US, "%04x:%04x",
                device.getVendorId(), device.getProductId());
    }

    private static String nameOf(UsbDevice device) {
        String name = device.getProductName();
        return name == null || name.trim().length() == 0 ? "USB printer" : name.trim();
    }

    /** The interface that takes print data: printer class, with a bulk OUT endpoint. */
    static UsbInterface printerInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface candidate = device.getInterface(i);
            if (candidate.getInterfaceClass() == UsbConstants.USB_CLASS_PRINTER
                    && bulkOut(candidate) != null) {
                return candidate;
            }
        }
        return null;
    }

    private static UsbEndpoint bulkOut(UsbInterface candidate) {
        for (int i = 0; i < candidate.getEndpointCount(); i++) {
            UsbEndpoint e = candidate.getEndpoint(i);
            if (e.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK
                    && e.getDirection() == UsbConstants.USB_DIR_OUT) {
                return e;
            }
        }
        return null;
    }

    public static boolean hasPermission(Context context, Device device) {
        UsbManager manager = manager(context);
        return manager != null && manager.hasPermission(device.usb);
    }

    /**
     * Put Android's "allow this app to use the printer?" dialog on screen.
     *
     * Nothing waits for the answer: once it is yes, the next print simply
     * works. The intent is scoped to this app, and mutable because Android
     * writes the answer into it.
     */
    public static void requestPermission(Context context, Device device) {
        requestPermission(context, device.usb);
    }

    private static void requestPermission(Context context, UsbDevice device) {
        UsbManager manager = manager(context);
        if (manager == null) {
            return;
        }
        Intent answer = new Intent(ACTION_PERMISSION).setPackage(context.getPackageName());
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        manager.requestPermission(device,
                PendingIntent.getBroadcast(context, 0, answer, flags));
    }

    /**
     * Send one job to the chosen USB printer.
     *
     * The link is kept open between prints. If a write on a kept link fails -
     * the cable was pulled and put back, say - the link is dropped and the job
     * goes once more on a fresh one. A failure on a fresh link is not retried:
     * by then part of the page may be on paper, and a second copy is worse.
     *
     * @return null on success, or a short reason to show and log
     */
    public static String send(Context context, byte[] payload) {
        String id = Settings.usbPrinterId();
        if (id.length() == 0) {
            return "no USB printer chosen";
        }
        UsbManager manager = manager(context);
        if (manager == null) {
            return "this device cannot host a USB printer";
        }

        synchronized (LOCK) {
            String lastProblem = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                long t0 = System.currentTimeMillis();
                boolean reused = connection != null && id.equals(connectedTo);
                try {
                    if (!reused) {
                        String problem = open(context, manager, id);
                        if (problem != null) {
                            // Unplugged or not allowed: trying again now
                            // would only say the same thing.
                            return problem;
                        }
                    }
                    long connected = System.currentTimeMillis();
                    write(payload);
                    Log.i(PrintServerService.TAG, "printed " + payload.length
                            + " bytes to " + Settings.printerName() + " over USB (link "
                            + (reused ? "reused" : "opened in " + (connected - t0) + "ms")
                            + ", sent in " + (System.currentTimeMillis() - connected) + "ms)");
                    return null;
                } catch (Exception e) {
                    lastProblem = String.valueOf(e.getMessage());
                    Log.i(PrintServerService.TAG, "USB print attempt " + (attempt + 1)
                            + " failed: " + lastProblem);
                    drop();
                    if (!reused) {
                        break;
                    }
                }
            }
            return lastProblem;
        }
    }

    /** Find the chosen printer, check we may use it, and claim it. */
    private static String open(Context context, UsbManager manager, String id) {
        drop();
        UsbDevice device = null;
        for (Device candidate : attached(context)) {
            if (candidate.id.equals(id)) {
                device = candidate.usb;
                break;
            }
        }
        if (device == null) {
            return "USB printer not plugged in";
        }
        if (!manager.hasPermission(device)) {
            requestPermission(context, device);
            return "no permission for the USB printer yet - tap OK on the screen";
        }
        UsbInterface printer = printerInterface(device);
        UsbDeviceConnection opened = manager.openDevice(device);
        if (opened == null) {
            return "could not open the USB printer";
        }
        if (!opened.claimInterface(printer, true)) {
            opened.close();
            return "the USB printer is held by another app";
        }
        connection = opened;
        claimed = printer;
        endpoint = bulkOut(printer);
        connectedTo = id;
        return null;
    }

    private static void write(byte[] payload) throws IOException {
        for (int offset = 0; offset < payload.length; ) {
            int length = Math.min(CHUNK, payload.length - offset);
            int sent = connection.bulkTransfer(endpoint, payload, offset, length, TIMEOUT_MS);
            if (sent <= 0) {
                throw new IOException("USB write stopped after " + offset + " of "
                        + payload.length + " bytes");
            }
            offset += sent;
        }
    }

    /** Let go of the printer, so the next print claims it afresh. */
    public static void drop() {
        synchronized (LOCK) {
            if (connection != null) {
                try {
                    if (claimed != null) {
                        connection.releaseInterface(claimed);
                    }
                    connection.close();
                } catch (Exception ignored) {
                    // releasing a printer that is already gone is not interesting
                }
            }
            connection = null;
            claimed = null;
            endpoint = null;
            connectedTo = "";
        }
    }
}
