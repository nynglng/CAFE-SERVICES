package com.cafeservices.printgateway;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/**
 * Where Android sends a USB printer when it is plugged in.
 *
 * Declaring this for USB_DEVICE_ATTACHED, with the printer-class filter in
 * res/xml/usb_printers.xml, is what puts "use by default for this USB device"
 * in front of the operator. Ticked once, Android hands the gateway the printer
 * every time it appears - after a replug, after a reboot - with no dialog,
 * which is the only way a USB printer stays usable on a counter where nobody
 * will be taught to answer one.
 *
 * Shows nothing. It lets go of any link to the printer's previous appearance,
 * makes sure the listener is up, and closes.
 */
public class UsbAttachActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Settings.init(this);
        Log.i(PrintServerService.TAG, "USB printer attached");
        UsbPrinter.drop();
        if (!PrintServerService.isRunning()) {
            Watchdog.start(this);
        }
        finish();
    }
}
