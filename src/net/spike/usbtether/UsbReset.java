package net.spike.usbtether;

final class UsbReset {
    static {
        System.loadLibrary("usbreset");
    }

    private UsbReset() {
    }

    static native int reset(int fileDescriptor);
}
