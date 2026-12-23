#include "../../main/cpp/k750_protocol.h"
#include "../../main/cpp/crt603_ccid.h"
#include "../../main/cpp/masung_escpos.h"
#include "../../main/cpp/mrz_parser.h"
#include "../../main/cpp/card_crypto.h"

#include <cassert>
#include <cstring>
#include <iostream>

using namespace ezinn::hal;

int main() {
    // 1. Verify K750 STX/Addr/Len/Payload/ETX/XOR protocol frame and round-trip parse
    {
        const uint8_t payload[3] = {0x46, 0x43, 0x37}; // FC7 -> Move to RF
        auto frame = K750Protocol::buildCommandFrame(0, payload, 3);
        assert(frame.size() == 10);
        assert(frame[0] == 0x02); // STX
        assert(frame[1] == '0' && frame[2] == '0');
        assert(frame[3] == 0x00 && frame[4] == 0x03);
        assert(frame[5] == 0x46 && frame[6] == 0x43 && frame[7] == 0x37);
        assert(frame[8] == 0x03); // ETX
        assert(frame[9] == K750Protocol::computeXor(frame.data(), 9));

        std::vector<uint8_t> parsed;
        assert(K750Protocol::parseResponseFrame(frame.data(), frame.size(), 0, parsed));
        assert(parsed.size() == 3 && parsed[0] == 0x46);

        // Corrupt checksum must fail
        auto corrupted = frame;
        corrupted.back() ^= 0x01;
        assert(!K750Protocol::parseResponseFrame(corrupted.data(), corrupted.size(), 0, parsed));

        // Verify K720/K750 AP sensor decoding (low cards s2=0x31 must NOT flag jam; empty s3=0x38; jam s2=0x32)
        K750SensorStatus lowStatus;
        const uint8_t lowBytes[4] = {0x30, 0x30, 0x31, 0x30};
        K750Protocol::decodeSensorBytes(lowBytes, lowStatus);
        assert(lowStatus.hopperPreEmpty && !lowStatus.cardJammed && !lowStatus.hopperEmpty);

        K750SensorStatus jamStatus;
        const uint8_t jamBytes[4] = {0x30, 0x30, 0x32, 0x31};
        K750Protocol::decodeSensorBytes(jamBytes, jamStatus);
        assert(jamStatus.cardJammed && jamStatus.cardAtMouth);

        K750SensorStatus emptyStatus;
        const uint8_t emptyBytes[4] = {0x30, 0x30, 0x38, 0x38};
        K750Protocol::decodeSensorBytes(emptyBytes, emptyStatus);
        assert(emptyStatus.hopperEmpty && emptyStatus.hopperPreEmpty && !emptyStatus.cardJammed);
    }

    // 2. Verify CRT-603 USB CCID framer & parser
    {
        auto uidApdu = Crt603Ccid::apduGetUid();
        auto ccid = Crt603Ccid::buildCcidXfrBlock(7, uidApdu.data(), uidApdu.size());
        assert(ccid.size() == 15);
        assert(ccid[0] == 0x6F && ccid[1] == 0x05 && ccid[6] == 7);

        // Simulate RDR_to_PC_DataBlock response with UID A47B2C19 + SW 90 00
        uint8_t rx[16] = {0x80, 0x06, 0, 0, 0, 0, 7, 0x00, 0x00, 0x00, 0xA4, 0x7B, 0x2C, 0x19, 0x90, 0x00};
        std::vector<uint8_t> out;
        uint8_t st = 0, err = 0;
        assert(Crt603Ccid::parseCcidDataBlock(rx, sizeof(rx), out, st, err));
        assert(out.size() == 6 && out[0] == 0xA4 && out[4] == 0x90 && out[5] == 0x00);
    }

    // 3. Verify Masung 80mm ESC/POS & 4-byte sensor bitmask decoder
    {
        auto qr = MasungEscPos::cmdQrCodeII("EZINN|EZ103|TX1", 6);
        assert(qr.size() > 26);
        assert(qr[0] == 0x13 && qr[1] == 0x50 && qr[2] == 0x48);

        const uint8_t ok[4] = {0x16, 0x00, 0x00, 0x00};
        assert(MasungEscPos::decodeStatus4(ok, 4).code == 0);

        const uint8_t paperOut[4] = {0x16, 0x00, 0x00, 0x60};
        auto rOut = MasungEscPos::decodeStatus4(paperOut, 4);
        assert(rOut.code == 7 && rOut.paperOut);

        const uint8_t coverOpen[4] = {0x16, 0x04, 0x00, 0x00};
        assert(MasungEscPos::decodeStatus4(coverOpen, 4).code == 3);
    }

    // 4. Verify ICAO 9303 MRZ parser (TD3 + TD1 + expired + forged check-digit)
    {
        const std::string mrz =
            "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\n"
            "L898902C36UTO7408122F3204153ZE184226B<<<<<16";
        auto res = MrzParser::parseAndValidate(mrz, 2026, 12, 14);
        assert(res.validFormat && res.checkDigitsValid && !res.isExpired);
        assert(res.fullName == "ANNA MARIA ERIKSSON");
        assert(res.documentNumber == "L898902C3");

        auto forged = MrzParser::parseAndValidate(
            "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\n"
            "L898902C39UTO7408122F3204153ZE184226B<<<<<16", 2026, 12, 14);
        assert(forged.validFormat && !forged.checkDigitsValid);

        const std::string td1 =
            "IDUTOD231458907<<<<<<<<<<<<<<<\n"
            "7408122F3204153UTO<<<<<<<<<<<2\n"
            "ERIKSSON<<ANNA<MARIA<<<<<<<<<<";
        auto td1Res = MrzParser::parseAndValidate(td1, 2026, 12, 14);
        assert(td1Res.validFormat && td1Res.checkDigitsValid && !td1Res.isExpired);
        assert(td1Res.documentType == "NATIONAL_ID");
        assert(td1Res.fullName == "ANNA MARIA ERIKSSON");

        // US AAMVA PDF417 Driving License
        const std::string usDl =
            "@\n\x1E\rANSI 636014090002DL00410268\n"
            "DLDAQD82940173\n"
            "DCSSAMPLE\n"
            "DACALEX\n"
            "DADROBERT\n"
            "DBB07141988\n"
            "DBA07142031\n"
            "DBC1\n"
            "DAJCA\n"
            "DCGUSA";
        auto dlRes = MrzParser::parseAndValidate(usDl, 2026, 12, 14);
        assert(dlRes.validFormat && dlRes.checkDigitsValid && !dlRes.isExpired);
        assert(dlRes.documentType == "DRIVING_LICENSE");
        assert(dlRes.documentNumber == "D82940173");
        assert(dlRes.fullName == "ALEX ROBERT SAMPLE");
        assert(dlRes.dateOfBirth == "1988-07-14");
        assert(dlRes.expiryDate == "2031-07-14");
        assert(dlRes.issuingCountry == "USA-CA");

        // EU TD1 Driving License
        const std::string euDl =
            "DLDEUD918402159<<<<<<<<<<<<<<<\n"
            "8905215M3308154DEU<<<<<<<<<<<2\n"
            "WEBER<<LUKAS<<<<<<<<<<<<<<<<<<";
        auto euDlRes = MrzParser::parseAndValidate(euDl, 2026, 12, 14);
        assert(euDlRes.validFormat && euDlRes.checkDigitsValid && !euDlRes.isExpired);
        assert(euDlRes.documentType == "DRIVING_LICENSE");
        assert(euDlRes.documentNumber == "D91840215");
        assert(euDlRes.fullName == "LUKAS WEBER");
    }

    // 5. Verify C++ HMAC-SHA256 48-byte Mifare room key encode & tamper detect
    {
        auto sec = CardCrypto::encodeRoomKey48("BK-103", "103", 1, 1700000000LL, 1700172800LL, true);
        assert(CardCrypto::verifyRoomKey48(sec.data()));
        sec[8] ^= 0xFF;
        assert(!CardCrypto::verifyRoomKey48(sec.data()));
    }

    std::cout << "ALL C++17 HAL PROTOCOL CHECKPOINTS PASSED!" << std::endl;
    return 0;
}
