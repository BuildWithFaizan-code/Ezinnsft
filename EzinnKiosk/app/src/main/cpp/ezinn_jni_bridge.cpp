#include <jni.h>
#include <string>
#include <vector>
#include <mutex>

#include "serial_port.h"
#include "k750_protocol.h"
#include "crt603_ccid.h"
#include "masung_escpos.h"
#include "mrz_parser.h"
#include "card_crypto.h"

using namespace ezinn::hal;

namespace {
std::mutex gK750Mutex;
SerialPort gK750Serial;
K750Protocol gK750(gK750Serial, 0);

std::mutex gPrinterSerialMutex;
SerialPort gPrinterSerial;

std::string toStdString(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

jbyteArray toJByteArray(JNIEnv* env, const uint8_t* data, size_t len) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(len));
    if (arr && len > 0) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(data));
    }
    return arr;
}
} // namespace

extern "C" {

// ==================== Serial Probe ====================
JNIEXPORT jobjectArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeProbeSerialPorts(JNIEnv* env, jobject) {
    auto ports = SerialPort::probeCandidatePorts();
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(ports.size()), strCls, nullptr);
    for (size_t i = 0; i < ports.size(); ++i) {
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), env->NewStringUTF(ports[i].c_str()));
    }
    return arr;
}

// ==================== K750 Card Dispenser ====================
JNIEXPORT jint JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeK750Open(JNIEnv* env, jobject, jstring portPath, jint baudrate) {
    std::lock_guard<std::mutex> lock(gK750Mutex);
    std::string path = toStdString(env, portPath);
    if (!gK750Serial.openPort(path, baudrate)) return -101;
    uint8_t foundAddr = 0;
    if (gK750.autoDetectAddress(foundAddr) == 0) {
        return static_cast<jint>(foundAddr);
    }
    gK750.setAddress(0);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeK750Close(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(gK750Mutex);
    gK750Serial.closePort();
}

JNIEXPORT jintArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeK750QuerySensors(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(gK750Mutex);
    K750SensorStatus st = gK750.querySensors();
    jint vals[11] = {
        st.ok ? 1 : 0,
        st.hopperEmpty ? 1 : 0,
        st.hopperPreEmpty ? 1 : 0,
        st.cardAtMouth ? 1 : 0,
        st.cardAtRfPos ? 1 : 0,
        st.cardJammed ? 1 : 0,
        st.errorCode,
        static_cast<jint>(st.rawBytes[0]),
        static_cast<jint>(st.rawBytes[1]),
        static_cast<jint>(st.rawBytes[2]),
        static_cast<jint>(st.rawBytes[3])
    };
    jintArray out = env->NewIntArray(11);
    env->SetIntArrayRegion(out, 0, 11, vals);
    return out;
}

JNIEXPORT jint JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeK750TransportCmd(JNIEnv*, jobject, jint cmdCode) {
    std::lock_guard<std::mutex> lock(gK750Mutex);
    switch (cmdCode) {
        case 0: return gK750.resetDispenser();
        case 1: return gK750.moveCardToRfPosition();
        case 2: return gK750.moveCardToMouthPosition();
        case 3: return gK750.ejectCardOut();
        case 4: return gK750.enableFrontIntake();
        case 5: return gK750.captureToRecycleBox();
        case 6: return gK750.captureCard();
        default: return -200;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeK750GetCardUid(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(gK750Mutex);
    if (gK750.s50DetectCard() != 0) return nullptr;
    std::vector<uint8_t> uid;
    if (gK750.s50GetCardUid(uid) != 0) return nullptr;
    return toJByteArray(env, uid.data(), uid.size());
}

JNIEXPORT jint JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeK750WriteSectorBlocks(
    JNIEnv* env, jobject, jint sector, jbyteArray key6, jbyteArray payload48
) {
    std::lock_guard<std::mutex> lock(gK750Mutex);
    if (!key6 || !payload48 || env->GetArrayLength(key6) < 6 || env->GetArrayLength(payload48) < 48) {
        return -200;
    }
    jbyte kBuf[6]{};
    jbyte pBuf[48]{};
    env->GetByteArrayRegion(key6, 0, 6, kBuf);
    env->GetByteArrayRegion(payload48, 0, 48, pBuf);

    int rc = gK750.s50LoadKey(0x30, static_cast<uint8_t>(sector), reinterpret_cast<const uint8_t*>(kBuf));
    if (rc != 0) {
        rc = gK750.s50LoadKey(0x60, static_cast<uint8_t>(sector), reinterpret_cast<const uint8_t*>(kBuf));
    }
    if (rc != 0) return -1000 - rc;

    for (uint8_t b = 0; b < 3; ++b) {
        rc = gK750.s50WriteBlock(static_cast<uint8_t>(sector), b, reinterpret_cast<const uint8_t*>(pBuf + b * 16));
        if (rc != 0) return -2000 - rc;
    }
    // Immediate read-back verify
    uint8_t verifyBuf[48]{};
    for (uint8_t b = 0; b < 3; ++b) {
        rc = gK750.s50ReadBlock(static_cast<uint8_t>(sector), b, verifyBuf + b * 16);
        if (rc != 0) return -3000 - rc;
    }
    return (std::memcmp(verifyBuf, pBuf, 48) == 0) ? 0 : -4;
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeK750ReadSectorBlocks(
    JNIEnv* env, jobject, jint sector, jbyteArray key6
) {
    std::lock_guard<std::mutex> lock(gK750Mutex);
    if (!key6 || env->GetArrayLength(key6) < 6) return nullptr;
    jbyte kBuf[6]{};
    env->GetByteArrayRegion(key6, 0, 6, kBuf);
    if (gK750.s50LoadKey(0x30, static_cast<uint8_t>(sector), reinterpret_cast<const uint8_t*>(kBuf)) != 0 &&
        gK750.s50LoadKey(0x60, static_cast<uint8_t>(sector), reinterpret_cast<const uint8_t*>(kBuf)) != 0) {
        return nullptr;
    }
    uint8_t buf[48]{};
    for (uint8_t b = 0; b < 3; ++b) {
        if (gK750.s50ReadBlock(static_cast<uint8_t>(sector), b, buf + b * 16) != 0) {
            return nullptr;
        }
    }
    return toJByteArray(env, buf, 48);
}

// ==================== CRT-603 CCID & APDU Builders ====================
JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeCrt603BuildPowerOn(JNIEnv* env, jobject, jint seq) {
    auto ccid = Crt603Ccid::buildCcidPowerOn(static_cast<uint8_t>(seq));
    return toJByteArray(env, ccid.data(), ccid.size());
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeCrt603BuildEscape(
    JNIEnv* env, jobject, jint seq, jbyteArray ctrlCmd
) {
    jsize len = env->GetArrayLength(ctrlCmd);
    std::vector<uint8_t> buf(static_cast<size_t>(len));
    env->GetByteArrayRegion(ctrlCmd, 0, len, reinterpret_cast<jbyte*>(buf.data()));
    auto ccid = Crt603Ccid::buildCcidEscape(static_cast<uint8_t>(seq), buf.data(), buf.size());
    return toJByteArray(env, ccid.data(), ccid.size());
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeCrt603BuildXfr(
    JNIEnv* env, jobject, jint seq, jbyteArray apdu
) {
    jsize len = env->GetArrayLength(apdu);
    std::vector<uint8_t> buf(static_cast<size_t>(len));
    env->GetByteArrayRegion(apdu, 0, len, reinterpret_cast<jbyte*>(buf.data()));
    auto ccid = Crt603Ccid::buildCcidXfrBlock(static_cast<uint8_t>(seq), buf.data(), buf.size());
    return toJByteArray(env, ccid.data(), ccid.size());
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeCrt603BuildGetUid(JNIEnv* env, jobject, jint seq) {
    auto apdu = Crt603Ccid::apduGetUid();
    auto ccid = Crt603Ccid::buildCcidXfrBlock(static_cast<uint8_t>(seq), apdu.data(), apdu.size());
    return toJByteArray(env, ccid.data(), ccid.size());
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeCrt603ParseResponse(JNIEnv* env, jobject, jbyteArray rawRx) {
    jsize len = env->GetArrayLength(rawRx);
    std::vector<uint8_t> buf(static_cast<size_t>(len));
    env->GetByteArrayRegion(rawRx, 0, len, reinterpret_cast<jbyte*>(buf.data()));
    std::vector<uint8_t> payload;
    uint8_t st = 0, err = 0;
    if (!Crt603Ccid::parseCcidDataBlock(buf.data(), buf.size(), payload, st, err)) {
        return nullptr;
    }
    return toJByteArray(env, payload.data(), payload.size());
}

// ==================== Masung ESC/POS Receipt & Status ====================
JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeMasungStatusQuery(JNIEnv* env, jobject) {
    auto cmd = MasungEscPos::cmdStatusQuery4();
    return toJByteArray(env, cmd.data(), cmd.size());
}

JNIEXPORT jint JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeMasungDecodeStatus(JNIEnv* env, jobject, jbyteArray rx4) {
    if (!rx4 || env->GetArrayLength(rx4) < 4) return 2;
    jbyte buf[4]{};
    env->GetByteArrayRegion(rx4, 0, 4, buf);
    return MasungEscPos::decodeStatus4(reinterpret_cast<const uint8_t*>(buf), 4).code;
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeMasungBuildReceiptBytes(
    JNIEnv* env, jobject,
    jstring title, jstring bodyText, jstring qrPayload
) {
    std::string t = toStdString(env, title);
    std::string b = toStdString(env, bodyText);
    std::string q = toStdString(env, qrPayload);

    std::vector<uint8_t> out;
    auto append = [&out](const std::vector<uint8_t>& v) {
        out.insert(out.end(), v.begin(), v.end());
    };

    append(MasungEscPos::cmdInitClean());
    append(MasungEscPos::cmdAlignment(1));
    append(MasungEscPos::cmdBold(true));
    append(MasungEscPos::cmdTextSize(1, 1));
    append(MasungEscPos::cmdTextLine(t));
    append(MasungEscPos::cmdBold(false));
    append(MasungEscPos::cmdTextSize(0, 0));
    append(MasungEscPos::cmdAlignment(0));
    append(MasungEscPos::cmdTextLine(b));
    if (!q.empty()) {
        append(MasungEscPos::cmdAlignment(1));
        append(MasungEscPos::cmdQrCodeII(q, 6));
        append(MasungEscPos::cmdTextLine(""));
    }
    append(MasungEscPos::cmdFeedLines(5));
    append(MasungEscPos::cmdCutPaper(false));
    return toJByteArray(env, out.data(), out.size());
}

JNIEXPORT jint JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeMasungSerialPrint(
    JNIEnv* env, jobject, jstring portPath, jint baudrate, jbyteArray printBytes
) {
    std::lock_guard<std::mutex> lock(gPrinterSerialMutex);
    std::string path = toStdString(env, portPath);
    if (!gPrinterSerial.isOpen() && !gPrinterSerial.openPort(path, baudrate)) {
        return -101;
    }
    jsize len = env->GetArrayLength(printBytes);
    std::vector<uint8_t> buf(static_cast<size_t>(len));
    env->GetByteArrayRegion(printBytes, 0, len, reinterpret_cast<jbyte*>(buf.data()));
    return gPrinterSerial.writeAll(buf.data(), buf.size()) ? 0 : -106;
}

// ==================== ICAO 9303 MRZ Parser ====================
JNIEXPORT jobjectArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeParseMrz(
    JNIEnv* env, jobject, jstring rawMrz, jint year, jint month, jint day
) {
    std::string raw = toStdString(env, rawMrz);
    ParsedMrzResult r = MrzParser::parseAndValidate(raw, year, month, day);
    // Returns 11-element String[]:
    // [0] validFormat("1"/"0"), [1] checkDigits("1"/"0"), [2] isExpired("1"/"0"),
    // [3] docType, [4] fullName, [5] firstName, [6] lastName, [7] docNum,
    // [8] nationality, [9] dob, [10] expiry, [11] sex, [12] validationNote
    const char* fields[13] = {
        r.validFormat ? "1" : "0",
        r.checkDigitsValid ? "1" : "0",
        r.isExpired ? "1" : "0",
        r.documentType.c_str(),
        r.fullName.c_str(),
        r.firstName.c_str(),
        r.lastName.c_str(),
        r.documentNumber.c_str(),
        r.nationality.c_str(),
        r.dateOfBirth.c_str(),
        r.expiryDate.c_str(),
        r.sex.c_str(),
        r.validationNote.c_str()
    };
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(13, strCls, nullptr);
    for (int i = 0; i < 13; ++i) {
        env->SetObjectArrayElement(arr, i, env->NewStringUTF(fields[i]));
    }
    return arr;
}

// ==================== Room Key Crypto ====================
JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeEncodeRoomCardSector(
    JNIEnv* env, jobject,
    jstring bookingId, jstring roomNumber, jint keySeq,
    jlong validFromSec, jlong validUntilSec, jboolean active
) {
    auto encoded = CardCrypto::encodeRoomKey48(
        toStdString(env, bookingId),
        toStdString(env, roomNumber),
        keySeq,
        validFromSec,
        validUntilSec,
        active == JNI_TRUE
    );
    return toJByteArray(env, encoded.data(), encoded.size());
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeEncodeRoomCardSectorV2(
    JNIEnv* env, jobject,
    jstring cardKey, jstring bookingId, jstring roomNumber,
    jint keySeq, jlong validUntilSec, jboolean active
) {
    auto encoded = CardCrypto::encodeRoomKey48V2(
        toStdString(env, cardKey),
        toStdString(env, bookingId),
        toStdString(env, roomNumber),
        keySeq,
        validUntilSec,
        active == JNI_TRUE
    );
    return toJByteArray(env, encoded.data(), encoded.size());
}

JNIEXPORT jbyteArray JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeFormatBlock4Key(
    JNIEnv* env, jobject, jstring secretKey
) {
    auto buf = CardCrypto::formatBlock4Key16(toStdString(env, secretKey));
    return toJByteArray(env, buf.data(), buf.size());
}

JNIEXPORT jstring JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeParseBlock4Key(
    JNIEnv* env, jobject, jbyteArray block16
) {
    if (!block16 || env->GetArrayLength(block16) < 16) return env->NewStringUTF("");
    jbyte buf[16]{};
    env->GetByteArrayRegion(block16, 0, 16, buf);
    std::string key = CardCrypto::parseBlock4Key16(reinterpret_cast<const uint8_t*>(buf));
    return env->NewStringUTF(key.c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_ezinn_kiosk_hardware_jni_NativeHalBridge_nativeVerifyRoomCardSector(
    JNIEnv* env, jobject, jbyteArray sector48
) {
    if (!sector48 || env->GetArrayLength(sector48) < 48) return JNI_FALSE;
    jbyte buf[48]{};
    env->GetByteArrayRegion(sector48, 0, 48, buf);
    return CardCrypto::verifyRoomKey48(reinterpret_cast<const uint8_t*>(buf)) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
