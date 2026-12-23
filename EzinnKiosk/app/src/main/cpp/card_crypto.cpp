#include "card_crypto.h"
#include <algorithm>
#include <cstring>

namespace ezinn::hal {

namespace {
constexpr uint32_t K[64] = {
    0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
    0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
    0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
    0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
    0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
    0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
    0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
    0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u
};

inline uint32_t rotr(uint32_t x, uint32_t n) { return (x >> n) | (x << (32 - n)); }

void writeBe16(uint8_t* dst, uint16_t v) {
    dst[0] = static_cast<uint8_t>((v >> 8) & 0xFF);
    dst[1] = static_cast<uint8_t>(v & 0xFF);
}

void writeBe32(uint8_t* dst, uint32_t v) {
    dst[0] = static_cast<uint8_t>((v >> 24) & 0xFF);
    dst[1] = static_cast<uint8_t>((v >> 16) & 0xFF);
    dst[2] = static_cast<uint8_t>((v >> 8) & 0xFF);
    dst[3] = static_cast<uint8_t>(v & 0xFF);
}

void writeBe64(uint8_t* dst, uint64_t v) {
    writeBe32(dst, static_cast<uint32_t>((v >> 32) & 0xFFFFFFFFu));
    writeBe32(dst + 4, static_cast<uint32_t>(v & 0xFFFFFFFFu));
}

const char kHotelKey[] = "EZINN-KIOSK-LOCAL-CARD-AUTH-2026";
} // namespace

std::array<uint8_t, 32> CardCrypto::sha256(const uint8_t* data, size_t len) {
    uint32_t h[8] = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u
    };

    std::vector<uint8_t> msg(data, data + len);
    uint64_t bitLen = static_cast<uint64_t>(len) * 8ULL;
    msg.push_back(0x80);
    while ((msg.size() % 64) != 56) msg.push_back(0x00);
    for (int i = 7; i >= 0; --i) {
        msg.push_back(static_cast<uint8_t>((bitLen >> (i * 8)) & 0xFF));
    }

    for (size_t offset = 0; offset < msg.size(); offset += 64) {
        uint32_t w[64]{};
        for (int i = 0; i < 16; ++i) {
            size_t j = offset + i * 4;
            w[i] = (static_cast<uint32_t>(msg[j]) << 24)
                 | (static_cast<uint32_t>(msg[j + 1]) << 16)
                 | (static_cast<uint32_t>(msg[j + 2]) << 8)
                 | static_cast<uint32_t>(msg[j + 3]);
        }
        for (int i = 16; i < 64; ++i) {
            uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
            uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
        for (int i = 0; i < 64; ++i) {
            uint32_t S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
            uint32_t ch = (e & f) ^ ((~e) & g);
            uint32_t temp1 = hh + S1 + ch + K[i] + w[i];
            uint32_t S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
            uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            uint32_t temp2 = S0 + maj;
            hh = g; g = f; f = e; e = d + temp1;
            d = c; c = b; b = a; a = temp1 + temp2;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d;
        h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
    }

    std::array<uint8_t, 32> out{};
    for (int i = 0; i < 8; ++i) {
        writeBe32(out.data() + i * 4, h[i]);
    }
    return out;
}

std::array<uint8_t, 32> CardCrypto::hmacSha256(const uint8_t* key, size_t keyLen, const uint8_t* data, size_t dataLen) {
    uint8_t kPad[64]{};
    if (keyLen > 64) {
        auto hashed = sha256(key, keyLen);
        std::memcpy(kPad, hashed.data(), 32);
    } else {
        std::memcpy(kPad, key, keyLen);
    }

    std::vector<uint8_t> inner(64 + dataLen);
    for (size_t i = 0; i < 64; ++i) inner[i] = kPad[i] ^ 0x36;
    if (dataLen > 0) std::memcpy(inner.data() + 64, data, dataLen);
    auto innerHash = sha256(inner.data(), inner.size());

    std::vector<uint8_t> outer(64 + 32);
    for (size_t i = 0; i < 64; ++i) outer[i] = kPad[i] ^ 0x5c;
    std::memcpy(outer.data() + 64, innerHash.data(), 32);
    return sha256(outer.data(), outer.size());
}

int32_t CardCrypto::javaStringHashCode(const std::string& s) {
    uint32_t h = 0;
    for (unsigned char c : s) {
        h = 31u * h + static_cast<uint32_t>(c);
    }
    return static_cast<int32_t>(h);
}

std::array<uint8_t, 16> CardCrypto::formatBlock4Key16(const std::string& secretKey) {
    std::array<uint8_t, 16> buffer{};
    std::memcpy(buffer.data(), secretKey.c_str(), std::min<size_t>(secretKey.size(), 16));
    return buffer;
}

std::string CardCrypto::parseBlock4Key16(const uint8_t* block16) {
    if (!block16) return "";
    size_t len = 0;
    while (len < 16 && block16[len] != 0 && block16[len] != 0xFF) {
        if (block16[len] < 0x20 || block16[len] > 0x7E) return "";
        ++len;
    }
    while (len > 0 && block16[len - 1] == ' ') {
        --len;
    }
    return std::string(reinterpret_cast<const char*>(block16), len);
}

std::array<uint8_t, 48> CardCrypto::encodeRoomKey48(
    const std::string& bookingId,
    const std::string& roomNumber,
    int32_t keySeq,
    int64_t validFromSec,
    int64_t validUntilSec,
    bool active
) {
    std::array<uint8_t, 48> out{};
    writeBe16(out.data(), 0x455A); // "EZ"
    out[2] = 1;
    out[3] = active ? 1 : 0;
    size_t rLen = std::min<size_t>(roomNumber.size(), 8);
    std::memcpy(out.data() + 4, roomNumber.data(), rLen);
    writeBe32(out.data() + 12, static_cast<uint32_t>(javaStringHashCode(bookingId)));
    writeBe32(out.data() + 16, static_cast<uint32_t>(keySeq));
    writeBe64(out.data() + 20, static_cast<uint64_t>(validFromSec));
    writeBe64(out.data() + 28, static_cast<uint64_t>(validUntilSec));
    writeBe32(out.data() + 36, 0);

    auto mac = hmacSha256(
        reinterpret_cast<const uint8_t*>(kHotelKey),
        sizeof(kHotelKey) - 1,
        out.data(),
        40
    );
    std::memcpy(out.data() + 40, mac.data(), 8);
    return out;
}

std::array<uint8_t, 48> CardCrypto::encodeRoomKey48V2(
    const std::string& cardKey,
    const std::string& bookingId,
    const std::string& roomNumber,
    int32_t keySeq,
    int64_t validUntilSec,
    bool active
) {
    std::array<uint8_t, 48> out{};
    // Block 4 (bytes 0..15): 16-byte unique room key string
    auto block4 = formatBlock4Key16(cardKey);
    std::memcpy(out.data(), block4.data(), 16);

    // Block 5 (bytes 16..31): "EZ" + version 2 + active + roomNumber[8] + bookingHash[4]
    writeBe16(out.data() + 16, 0x455A); // "EZ"
    out[18] = 2;
    out[19] = active ? 1 : 0;
    size_t rLen = std::min<size_t>(roomNumber.size(), 8);
    std::memcpy(out.data() + 20, roomNumber.data(), rLen);
    writeBe32(out.data() + 28, static_cast<uint32_t>(javaStringHashCode(bookingId)));

    // Block 6 (bytes 32..47): keySeq[2] + validUntilSec[6] + HMAC-SHA256[8]
    writeBe16(out.data() + 32, static_cast<uint16_t>(keySeq & 0xFFFF));
    uint64_t uSec = static_cast<uint64_t>(validUntilSec);
    out[34] = static_cast<uint8_t>((uSec >> 40) & 0xFF);
    out[35] = static_cast<uint8_t>((uSec >> 32) & 0xFF);
    out[36] = static_cast<uint8_t>((uSec >> 24) & 0xFF);
    out[37] = static_cast<uint8_t>((uSec >> 16) & 0xFF);
    out[38] = static_cast<uint8_t>((uSec >> 8) & 0xFF);
    out[39] = static_cast<uint8_t>(uSec & 0xFF);

    auto mac = hmacSha256(
        reinterpret_cast<const uint8_t*>(kHotelKey),
        sizeof(kHotelKey) - 1,
        out.data(),
        40
    );
    std::memcpy(out.data() + 40, mac.data(), 8);
    return out;
}

bool CardCrypto::verifyRoomKey48(const uint8_t* sector48) {
    if (!sector48) return false;
    bool isV1 = (sector48[0] == 0x45 && sector48[1] == 0x5A && sector48[2] == 1);
    bool isV2 = (sector48[16] == 0x45 && sector48[17] == 0x5A && sector48[18] == 2);
    if (!isV1 && !isV2) return false;
    auto mac = hmacSha256(
        reinterpret_cast<const uint8_t*>(kHotelKey),
        sizeof(kHotelKey) - 1,
        sector48,
        40
    );
    return std::memcmp(mac.data(), sector48 + 40, 8) == 0;
}

} // namespace ezinn::hal
