package product.idcard.android;

/**
 * Exact JNI binding class matching libAndroidIDCard.so (Wintone / Sinosecu KR160 Android SDK).
 */
public class IDCardAPI {
    private static volatile boolean nativeLoaded = false;

    static {
        String[] auxLibs = { "CamDll", "CamDll2", "DLEngineOcr", "IDCardKernal", "IDCard" };
        for (String lib : auxLibs) {
            try {
                System.loadLibrary(lib);
            } catch (Throwable ignored) {
            }
        }
        try {
            System.loadLibrary("AndroidIDCard");
            nativeLoaded = true;
        } catch (Throwable ignored) {
            nativeLoaded = false;
        }
    }

    public static boolean isNativeLoaded() {
        return nativeLoaded;
    }

    public native int AcquireImage(int cardType);
    public native int AddIDCardID(int mainId, int[] subId);
    public native String ArabicToArabicNum(String input);
    public native int AutoProcessIDCard(int[] cardTypeFlags);
    public native int CheckDeviceOnline();
    public native int CheckDeviceOnlineEx();
    public native int CheckDeviceSI(String cmd, int len);
    public native int ClaasifyIDCard(int[] cardTypeFlags);
    public native int DetectDocument();
    public native void FreeIDCard();
    public native int FreeIDCardSL();
    public native int GetBarcodeCount();
    public native String GetBarcodeRecogResult(int index);
    public native int GetCardDirectionSL();
    public native int GetCardInfoSL(int a, int[] b, int[] c);
    public native String GetCurrentDevice();
    public native String GetDeviceSN();
    public native int GetDeviceType();
    public native String GetFieldName(int fieldIndex);
    public native String GetFieldNameSL(int cardType, int fieldIndex);
    public native int GetGrabSignalType();
    public native int GetHeadImageDataSL(int a, boolean[] b, int c, int[] d);
    public native String GetIDCardName();
    public native int GetImageDirectionSL();
    public native String GetRecogResult(int fieldIndex);
    public native String GetRecogResultSL(int cardType, int fieldIndex);
    public native int GetSubId();
    public native int GetSupportSID();
    public native String GetVersionInfo();
    public native int InitIDCard(String userId, int nType, String lpDirectory);
    public native int InitIDCardSL(String userId, int nType, String lpDirectory, int flag);
    public native int LoadImageDataSL(boolean[] a, int b, int c, int d, int e, int f, int g);
    public native int LoadImageToMemory(String path, int type);
    public native String RecogBarCode();
    public native int RecogBarCodeNum(int num);
    public native int RecogChipCard(int a, int b, int c);
    public native int RecogCommonCard(int a);
    public native int RecogGeneralMRZCard(int a, int b);
    public native int RecogIDCard();
    public native int RecogIDCardEX(int mainId, int subId);
    public native int RecogIDCardSL(int a);
    public native int SaveHeadImage(String path);
    public native int SaveImage(String path);
    public native int SaveImageEx(String path, int type);
    public native int SetAcquireImageType(int lightType, int imageType);
    public native int SetConfigByFile(String filePath);
    public native int SetIDCardID(int mainId, int[] subId);
    public native int SetIOStatus(int ioIndex, int status);
    public native int SetLanguage(int lang);
    public native int SetRecogChipCardAttributeSL(int attr);
    public native int WriteDeviceSI(String cmd, int len);
}
