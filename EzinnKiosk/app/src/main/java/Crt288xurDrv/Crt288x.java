package Crt288xurDrv;

/**
 * JNI wrapper matching native exports in Creator libcrt288xur_drv.so (CRT-285 / CRT-603 USB HID).
 * Native method names, package (Crt288xurDrv), and signatures must match the prebuilt .so exports verbatim.
 */
public class Crt288x {
    public static final int CRT_SUCCESS = 0;
    private static Crt288x mCrt288x = null;
    private static volatile boolean nativeLoaded = false;

    static {
        try {
            System.loadLibrary("crt288xur_drv");
            nativeLoaded = true;
        } catch (UnsatisfiedLinkError ignored) {
            nativeLoaded = false;
        }
    }

    public static boolean isNativeLoaded() {
        return nativeLoaded;
    }

    public static synchronized Crt288x getInstance() {
        if (mCrt288x == null) {
            mCrt288x = new Crt288x();
        }
        return mCrt288x;
    }

    public native int OpenHidDevice(int fd);
    public native int OpenUsbDevice(int fd);
    public native int OpenDevice(char[] dev, int baud);
    public native int CloseDevice();
    public native int InitDev(int mode, byte[] param);
    public native int GetDllVersion(char[] version);
    public native int SetLogModel(int model);
    public native int SetLogCatModel(int model);

    public native int GetCardStatus();
    public native int GetICType();
    public native int GetRFType();
    public native int BeeControl(int mode, int timeMs);

    public native int ChipPower(int cardType, int powerType, byte[] outData, int[] outLen);
    public native int ChipIO(int apduLen, int slot, byte[] apdu, int[] outLen, byte[] outData);
    public native int ExeCommand(int cmdLen, byte[] cmd, int[] outLen, byte[] outData, byte[] outSw);

    public native int MifareKeyProcess(int cmd, int keyType, int sector, int keyLen, byte[] keyBytes);
    public native int MifareCardProcess(int cmd, int sector, int block, int blockCount, int[] outLen, byte[] data);
}
