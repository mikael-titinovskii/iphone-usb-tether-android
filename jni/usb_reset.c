#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>

JNIEXPORT jint JNICALL
Java_net_spike_usbtether_UsbReset_reset(JNIEnv *env, jclass clazz, jint fd) {
    int result = ioctl(fd, USBDEVFS_RESET, 0);
    return result < 0 ? -errno : result;
}
