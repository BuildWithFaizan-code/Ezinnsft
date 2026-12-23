#include "k750_protocol.h"
#include <cstring>
#include <cstdio>

#ifdef __ANDROID__
#include <android/log.h>
#define K750_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "K750_NATIVE", __VA_ARGS__)
#else
#define K750_LOGI(...) ((void)0)
#endif

static std::string toHexStr(const uint8_t* data, size_t len) {
    std::string out;
    char buf[4];
    for (size_t i = 0; i < len && i < 32; ++i) {
        std::snprintf(buf, sizeof(buf), "%02X", data[i]);
        if (i > 0) out.push_back(' ');
        out += buf;
    }
    return out;
}

namespace ezinn::hal {

uint8_t K750Protocol::computeXor(const uint8_t* data, size_t len) {
    uint8_t x = 0;
    for (size_t i = 0; i < len; ++i) {
        x ^= data[i];
    }
    return x;
}

void K750Protocol::encodeAddress(uint8_t addr, uint8_t& outHi, uint8_t& outLo) {
    if (addr <= 9) {
        outHi = '0';
        outLo = static_cast<uint8_t>('0' + addr);
    } else {
        outHi = '1';
        outLo = static_cast<uint8_t>('0' + (addr - 10));
    }
}

std::vector<uint8_t> K750Protocol::buildCommandFrame(uint8_t addr, const uint8_t* payload, size_t payloadLen) {
    uint8_t hi = '0', lo = '0';
    encodeAddress(addr, hi, lo);
    std::vector<uint8_t> frame;
    frame.reserve(7 + payloadLen);
    frame.push_back(STX);
    frame.push_back(hi);
    frame.push_back(lo);
    frame.push_back(static_cast<uint8_t>((payloadLen >> 8) & 0xFF));
    frame.push_back(static_cast<uint8_t>(payloadLen & 0xFF));
    for (size_t i = 0; i < payloadLen; ++i) {
        frame.push_back(payload[i]);
    }
    frame.push_back(ETX);
    uint8_t bcc = computeXor(frame.data(), frame.size());
    frame.push_back(bcc);
    return frame;
}

std::vector<uint8_t> K750Protocol::buildEnqFrame(uint8_t addr) {
    uint8_t hi = '0', lo = '0';
    encodeAddress(addr, hi, lo);
    return {ENQ, hi, lo};
}

bool K750Protocol::parseResponseFrame(const uint8_t* raw, size_t rawLen, uint8_t expectedAddr, std::vector<uint8_t>& outPayload) {
    if (!raw || rawLen < 7 || raw[0] != STX) return false;
    uint8_t hi = '0', lo = '0';
    encodeAddress(expectedAddr, hi, lo);
    if (raw[1] != hi || raw[2] != lo) return false;

    size_t payloadLen = (static_cast<size_t>(raw[3]) << 8) | static_cast<size_t>(raw[4]);
    size_t expectedTotal = 5 + payloadLen + 2; // + ETX + XOR
    if (rawLen < expectedTotal) return false;
    if (raw[5 + payloadLen] != ETX) return false;

    uint8_t expectedXor = computeXor(raw, 5 + payloadLen + 1);
    if (raw[5 + payloadLen + 1] != expectedXor) return false;

    outPayload.assign(raw + 5, raw + 5 + payloadLen);
    return true;
}

int K750Protocol::exchangeCommand(const uint8_t* payload, size_t len, std::vector<uint8_t>& outRespPayload, int timeoutMs) {
    if (!port_.isOpen()) return -101;
    port_.flushInput();

    auto txFrame = buildCommandFrame(addr_, payload, len);
    if (!port_.writeAll(txFrame.data(), txFrame.size())) {
        return -106;
    }

    uint8_t ackBuf[3]{};
    int ackRead = port_.readExact(ackBuf, 3, timeoutMs);
    if (ackRead < 1) {
        K750_LOGI("cmd=%s ACK timeout ackRead=%d", toHexStr(payload, len).c_str(), ackRead);
        port_.flushInput();
        return -103;
    }
    if (ackBuf[0] == NAK) {
        K750_LOGI("cmd=%s NAK", toHexStr(payload, len).c_str());
        return -11;
    }
    if (ackBuf[0] != ACK) {
        K750_LOGI("cmd=%s unexpected ack0=0x%02X (read=%d)", toHexStr(payload, len).c_str(), ackBuf[0], ackRead);
        port_.flushInput();
        return -120;
    }

    auto enqFrame = buildEnqFrame(addr_);
    if (!port_.writeAll(enqFrame.data(), enqFrame.size())) {
        return -106;
    }

    uint8_t header[5]{};
    int hdrRead = port_.readExact(header, 5, timeoutMs);
    if (hdrRead != 5) {
        K750_LOGI("cmd=%s hdr timeout hdrRead=%d", toHexStr(payload, len).c_str(), hdrRead);
        port_.flushInput();
        return -103;
    }
    if (header[0] != STX) {
        K750_LOGI("cmd=%s bad hdr0=0x%02X", toHexStr(payload, len).c_str(), header[0]);
        return -121;
    }

    size_t bodyLen = (static_cast<size_t>(header[3]) << 8) | static_cast<size_t>(header[4]);
    if (bodyLen > 450) return -104;

    std::vector<uint8_t> full(5 + bodyLen + 2);
    std::memcpy(full.data(), header, 5);
    int tailRead = port_.readExact(full.data() + 5, bodyLen + 2, timeoutMs);
    if (tailRead != static_cast<int>(bodyLen + 2)) {
        K750_LOGI("cmd=%s tail timeout tailRead=%d want=%zu", toHexStr(payload, len).c_str(), tailRead, bodyLen + 2);
        return -103;
    }

    if (!parseResponseFrame(full.data(), full.size(), addr_, outRespPayload)) {
        K750_LOGI("cmd=%s bad CRC/ETX raw=%s", toHexStr(payload, len).c_str(), toHexStr(full.data(), full.size()).c_str());
        return -121;
    }
    if (payload[0] == 0x3B) {
        K750_LOGI("cmd=%s resp=%s", toHexStr(payload, len).c_str(), toHexStr(outRespPayload.data(), outRespPayload.size()).c_str());
    }
    return 0;
}

int K750Protocol::sendSimpleCommand(const uint8_t* payload, size_t len, int timeoutMs) {
    if (!port_.isOpen()) return -101;
    port_.flushInput();
    auto txFrame = buildCommandFrame(addr_, payload, len);
    if (!port_.writeAll(txFrame.data(), txFrame.size())) return -106;

    uint8_t ackBuf[3]{};
    int r = port_.readExact(ackBuf, 3, timeoutMs);
    if (r < 1) return -103;
    if (ackBuf[0] == NAK) return -11;
    if (ackBuf[0] != ACK) return -120;

    auto enqFrame = buildEnqFrame(addr_);
    if (!port_.writeAll(enqFrame.data(), enqFrame.size())) return -106;
    port_.flushInput();
    return 0;
}

int K750Protocol::autoDetectAddress(uint8_t& outFoundAddr) {
    const uint8_t ap[2] = {0x41, 0x50}; // Query AP first (non-destructive, fast)
    uint8_t orig = addr_;
    std::vector<uint8_t> resp;
    for (uint8_t a = 0; a <= 15; ++a) {
        addr_ = a;
        if (exchangeCommand(ap, 2, resp, 350) == 0 && resp.size() >= 6 && resp[0] == 0x53 && resp[1] == 0x46) {
            outFoundAddr = a;
            return 0;
        }
    }
    addr_ = orig;
    return -1;
}

void K750Protocol::decodeSensorBytes(const uint8_t s[4], K750SensorStatus& st) {
    st.rawBytes[0] = s[0];
    st.rawBytes[1] = s[1];
    st.rawBytes[2] = s[2];
    st.rawBytes[3] = s[3];

    // Per K720/K750 sensor specification (s0=machine, s1=action, s2=box/jam, s3=card position/empty):
    // s2: 0x30=normal, 0x31=low/pre-empty, 0x32=jam, 0x34=double-card, 0x38=box-full/not-enough
    // s3: 0x30=none, 0x31=mouth, 0x33=RF pos, 0x38=hopper empty, 0x39/0x3B=sensor1/1-2, 0x3E=sensor2-3
    const uint8_t s0 = s[0], s1 = s[1], s2 = s[2], s3 = s[3];
    st.cardAtMouth = (s3 == 0x31 || s3 == 0x35 || s3 == 0x39 || s3 == 0x3B);
    st.cardAtRfPos = (s3 == 0x33 || s3 == 0x3E);
    st.hopperPreEmpty = (s2 == 0x31 || s2 == 0x38);
    st.hopperEmpty = (s3 == 0x38);
    st.cardJammed = (s2 == 0x32 || s2 == 0x34 || s0 == 0x32 || s0 == 0x34 || s1 == 0x31 || s1 == 0x32);
}

K750SensorStatus K750Protocol::querySensors() {
    K750SensorStatus st;
    const uint8_t ap[2] = {0x41, 0x50}; // 'A', 'P'
    std::vector<uint8_t> resp;
    int rc = exchangeCommand(ap, 2, resp);
    if (rc != 0) {
        st.errorCode = rc;
        return st;
    }
    // Response payload starts with 'S','F', s0, s1, s2, s3 (per K720_SensorQuery)
    if (resp.size() >= 6 && resp[0] == 0x53 && resp[1] == 0x46) {
        st.ok = true;
        decodeSensorBytes(&resp[2], st);
    } else if (resp.size() >= 3) {
        st.errorCode = resp[2];
    } else {
        st.errorCode = -1;
    }
    return st;
}

int K750Protocol::resetDispenser() {
    const uint8_t cmd[2] = {0x52, 0x53};
    return sendSimpleCommand(cmd, 2);
}

int K750Protocol::moveCardToRfPosition() {
    const uint8_t cmd[3] = {0x46, 0x43, 0x37}; // FC7
    return sendSimpleCommand(cmd, 3);
}

int K750Protocol::moveCardToMouthPosition() {
    const uint8_t cmd[3] = {0x46, 0x43, 0x34}; // FC4
    return sendSimpleCommand(cmd, 3);
}

int K750Protocol::ejectCardOut() {
    const uint8_t cmd[3] = {0x46, 0x43, 0x30}; // FC0
    return sendSimpleCommand(cmd, 3);
}

int K750Protocol::enableFrontIntake() {
    const uint8_t cmd[3] = {0x46, 0x43, 0x38}; // FC8
    return sendSimpleCommand(cmd, 3);
}

int K750Protocol::captureToRecycleBox() {
    const uint8_t cmd[2] = {0x44, 0x42}; // DB
    return sendSimpleCommand(cmd, 2);
}

int K750Protocol::captureCard() {
    const uint8_t cmd[2] = {0x43, 0x50}; // CP
    return sendSimpleCommand(cmd, 2);
}

int K750Protocol::s50DetectCard() {
    const uint8_t cmd[2] = {0x3B, 0x30};
    std::vector<uint8_t> resp;
    int rc = exchangeCommand(cmd, 2, resp, 5000);
    if (rc != 0) return rc;
    if (resp.size() >= 2 && resp[0] == 'P' && resp[1] == 0x3B) return 0;
    return resp.size() >= 4 ? resp[3] : -1;
}

int K750Protocol::s50GetCardUid(std::vector<uint8_t>& outUid) {
    const uint8_t cmd[2] = {0x3B, 0x31};
    std::vector<uint8_t> resp;
    int rc = exchangeCommand(cmd, 2, resp);
    if (rc != 0) return rc;
    if (resp.size() >= 7 && resp[0] == 'P' && resp[1] == 0x3B) {
        outUid.assign(resp.begin() + 3, resp.end());
        return 0;
    }
    return resp.size() >= 4 ? resp[3] : -1;
}

int K750Protocol::s50LoadKey(uint8_t keyType, uint8_t sector, const uint8_t key6[6]) {
    uint8_t cmd[10]{};
    cmd[0] = 0x3B;
    cmd[1] = 0x32;
    cmd[2] = keyType;
    cmd[3] = sector;
    std::memcpy(cmd + 4, key6, 6);
    std::vector<uint8_t> resp;
    int rc = exchangeCommand(cmd, 10, resp);
    if (rc != 0) return rc;
    return (resp.size() >= 2 && resp[0] == 'P' && resp[1] == 0x3B) ? 0 : -1;
}

int K750Protocol::s50ReadBlock(uint8_t sector, uint8_t relBlock, uint8_t out16[16]) {
    uint8_t absBlock = static_cast<uint8_t>(sector * 4 + relBlock);
    uint8_t cmd[3] = {0x3B, 0x33, absBlock};
    std::vector<uint8_t> resp;
    int rc = exchangeCommand(cmd, 3, resp);
    if (rc != 0) return rc;
    if (resp.size() >= 19 && resp[0] == 'P' && resp[1] == 0x3B) {
        std::memcpy(out16, resp.data() + 3, 16);
        return 0;
    }
    return -1;
}

int K750Protocol::s50WriteBlock(uint8_t sector, uint8_t relBlock, const uint8_t data16[16]) {
    if (relBlock >= 3) return -205; // Never write Mifare Sector Trailer block (3, 7, 11, 15, ...)
    uint8_t absBlock = static_cast<uint8_t>(sector * 4 + relBlock);
    if (absBlock < 4 || (absBlock % 4) == 3) return -205;
    uint8_t cmd[19]{};
    cmd[0] = 0x3B;
    cmd[1] = 0x34;
    cmd[2] = absBlock;
    std::memcpy(cmd + 3, data16, 16);
    std::vector<uint8_t> resp;
    int rc = exchangeCommand(cmd, 19, resp);
    if (rc != 0) return rc;
    return (resp.size() >= 2 && resp[0] == 'P' && resp[1] == 0x3B) ? 0 : -1;
}

} // namespace ezinn::hal
