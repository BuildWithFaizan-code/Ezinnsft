package com.ezinn.kiosk.hardware;

import com.ezinn.kiosk.hardware.IHardwareEventListener;

interface IKioskHardwareService {
    void registerListener(IHardwareEventListener listener);
    void unregisterListener(IHardwareEventListener listener);

    void setSimulationMode(boolean enabled);
    boolean isSimulationMode();

    void probeAllDevices();
    String getSnapshotJson();

    // Cash Acceptor & Recycler (ITL)
    boolean startCashSession(String currencyCode, in long[] inhibitedDenomsCents);
    void stopCashSession();
    long dispenseCash(String currencyCode, long targetCents);
    String getCashRecyclerLevelsJson();
    void setCashDispenseEnabled(boolean enabled);

    // K750 Room Key Dispenser
    String dispenseAndEncodeKey(String bookingId, String roomNumber, in byte[] sector48Payload);
    boolean captureAndRevokeKey(String expectedUid, in byte[] revokedSector48);

    // T-603 Contactless Tap Reader
    void startNfcTapWatch();
    void stopNfcTapWatch();
    boolean reencodeTappedCard(String expectedUid, in byte[] newSector48);

    // Masung 80mm Thermal Printer
    boolean printReceipt(String title, String bodyText, String qrPayload);

    // KR160 ID Scanner
    void startIdScan();
    void stopIdScan();
    void triggerIdScanNow();

    // Simulator Injectors for real-time testing without physical cabinet
    void simTriggerIdScan(String mrzPayload);
    void simInsertBanknote(String currencyCode, long valueCents);
    void simTapCard(String cardUidHex);
    void simInsertCardToDispenser(String cardUidHex);
    void simSetDeviceFault(String deviceName, boolean faulted, String reason);
}
