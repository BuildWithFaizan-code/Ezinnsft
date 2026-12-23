package com.ezinn.kiosk.hardware;

interface IHardwareEventListener {
    void onDeviceStatusChanged(String deviceName, String stateName, String detail);
    void onHardwareLog(String tag, String message);
    void onCashEvent(String eventType, String currencyCode, long valueCents, String message);
    void onCardTapped(String uidHex, String sectorHex);
    void onIdScanned(String rawMrz);
    void onIdDocumentCaptured(String rawPayload, String imagePath);
    void onSimulationModeChanged(boolean enabled);
}
