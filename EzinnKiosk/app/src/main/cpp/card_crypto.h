#ifndef EZINN_CARD_CRYPTO_H
#define EZINN_CARD_CRYPTO_H

#include <array>
#include <cstdint>
#include <string>
#include <vector>

namespace ezinn::hal {

class CardCrypto {
public:
    static std::array<uint8_t, 32> sha256(const uint8_t* data, size_t len);
    static std::array<uint8_t, 32> hmacSha256(const uint8_t* key, size_t keyLen, const uint8_t* data, size_t dataLen);

    static int32_t javaStringHashCode(const std::string& s);

    // Guards against writing Sector 0 Block 0 (UID) or any Sector Trailer (3, 7, 11, 15, ...).
    static bool isSafeMifareDataBlock(int absBlock) {
        return absBlock >= 4 && (absBlock % 4) != 3;
    }

    // Formats & parses 16-byte Sector 1 Block 4 key string (e.g. "KEY_5004_8821").
    static std::array<uint8_t, 16> formatBlock4Key16(const std::string& secretKey);
    static std::string parseBlock4Key16(const uint8_t* block16);

    // Produces bit-identical 48-byte Mifare Classic payload (V1 format).
    static std::array<uint8_t, 48> encodeRoomKey48(
        const std::string& bookingId,
        const std::string& roomNumber,
        int32_t keySeq,
        int64_t validFromSec,
        int64_t validUntilSec,
        bool active
    );

    // V2 Sector 1 (Blocks 4, 5, 6) format:
    // Block 4 (bytes 0..15): 16-byte ASCII unique key token (e.g. "KEY_5004_8821")
    // Block 5 (bytes 16..31): "EZ" + v2 + active + roomNumber[8] + bookingHash[4]
    // Block 6 (bytes 32..47): keySeq[2] + validUntilSec[6] + HMAC-SHA256[8]
    static std::array<uint8_t, 48> encodeRoomKey48V2(
        const std::string& cardKey,
        const std::string& bookingId,
        const std::string& roomNumber,
        int32_t keySeq,
        int64_t validUntilSec,
        bool active
    );

    static bool verifyRoomKey48(const uint8_t* sector48);
};

} // namespace ezinn::hal

#endif
