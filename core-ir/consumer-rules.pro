# usb-serial-for-android's UsbSerialProber instantiates driver classes reflectively by UsbDevice constructor.
-keep class * implements com.hoho.android.usbserial.driver.UsbSerialDriver {
    public <init>(android.hardware.usb.UsbDevice);
}
