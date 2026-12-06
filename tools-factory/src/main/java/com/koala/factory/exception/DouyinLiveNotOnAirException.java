package com.koala.factory.exception;

/**
 * Indicates that a Douyin live room was found, but it is not currently on air.
 */
public class DouyinLiveNotOnAirException extends IllegalStateException {
    private final Integer roomStatus;
    private final Integer itemStatus;
    private final String statusStr;

    public DouyinLiveNotOnAirException(Integer roomStatus, Integer itemStatus, String statusStr) {
        super("Douyin live room is not on air, roomStatus=" + roomStatus
                + ", itemStatus=" + itemStatus
                + ", statusStr=" + statusStr);
        this.roomStatus = roomStatus;
        this.itemStatus = itemStatus;
        this.statusStr = statusStr;
    }

    public Integer getRoomStatus() {
        return roomStatus;
    }

    public Integer getItemStatus() {
        return itemStatus;
    }

    public String getStatusStr() {
        return statusStr;
    }
}
