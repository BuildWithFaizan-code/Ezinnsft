#ifndef EZINN_K750_PROTOCOL_H
#define EZINN_K750_PROTOCOL_H

#include "serial_port.h"
#include <cstdint>
#include <string>
#include <vector>

namespace ezinn::hal {

/**
 * Native C++17 driver for TTCE-K720 / K730 / K750-L Electric Card Transceiver & Dispenser.
 * Implements exact wire protocol verified from K720_Dll.jar:
 *   TX Frame: [STX=0x02] [AddrHi] [AddrLo] [LenHi] [LenLo] [Payload...] [ETX=0x03] [XOR]
 *   Handshake: RX [ACK=0x06 ...] -> TX [ENQ=0x05, AddrHi, AddrLo] -> RX [STX, AddrHi, AddrLo, LenHi, LenLo, Payload..., ETX, XOR]
 */
struct K750SensorStatus {
    bool ok = false;
    bool hopperEmpty = false;
    bool hopperPreEmpty = false;
    bool cardAtMouth = false;
    bool cardAtRfPos = false;
    bool cardJammed = false;
    uint8_t rawBytes[4] = {0, 0, 0, 0};
    int errorCode = 0;
};

class K750Protocol {
public:
    static constexpr uint8_t STX = 0x02;
    static constexpr uint8_t ETX = 0x03;
    static constexpr uint8_t ENQ = 0x05;
    static constexpr uint8_t ACK = 0x06;
    static constexpr uint8_t NAK = 0x15;

    static uint8_t computeXor(const uint8_t* data, size_t len);
    static void encodeAddress(uint8_t addr, uint8_t& outHi, uint8_t& outLo);

    // Pure packet & sensor helpers (unit-testable without physical serial hardware).
    static std::vector<uint8_t> buildCommandFrame(uint8_t addr, const uint8_t* payload, size_t payloadLen);
    static std::vector<uint8_t> buildEnqFrame(uint8_t addr);
    static bool parseResponseFrame(const uint8_t* raw, size_t rawLen, uint8_t expectedAddr, std::vector<uint8_t>& outPayload);
    static void decodeSensorBytes(const uint8_t s[4], K750SensorStatus& outStatus);

    // Hardware operations over SerialPort
    explicit K750Protocol(SerialPort& port, uint8_t addr = 0) : port_(port), addr_(addr) {}
    void setAddress(uint8_t addr) { addr_ = addr; }
    uint8_t address() const { return addr_; }

    int autoDetectAddress(uint8_t& outFoundAddr);
    int sendSimpleCommand(const uint8_t* payload, size_t len, int timeoutMs = 2000);
    K750SensorStatus querySensors();

    // Physical card transport commands
    int resetDispenser();          // "RS" (0x52, 0x53)
    int moveCardToRfPosition();    // "FC7" (0x46, 0x43, 0x37)
    int moveCardToMouthPosition(); // "FC4" (0x46, 0x43, 0x34)
    int ejectCardOut();            // "FC0" (0x46, 0x43, 0x30)
    int enableFrontIntake();       // "FC8" (0x46, 0x43, 0x38)
    int captureToRecycleBox();     // "DB"  (0x44, 0x42)
    int captureCard();             // "CP"  (0x43, 0x50)

    // Built-in S50 Mifare RF commands
    int s50DetectCard();
    int s50GetCardUid(std::vector<uint8_t>& outUid);
    int s50LoadKey(uint8_t keyType, uint8_t sector, const uint8_t key6[6]);
    int s50ReadBlock(uint8_t sector, uint8_t relBlock, uint8_t out16[16]);
    int s50WriteBlock(uint8_t sector, uint8_t relBlock, const uint8_t data16[16]);

private:
    int exchangeCommand(const uint8_t* payload, size_t len, std::vector<uint8_t>& outRespPayload, int timeoutMs = 2500);

    SerialPort& port_;
    uint8_t addr_ = 0;
};

} // namespace ezinn::hal

#endif
