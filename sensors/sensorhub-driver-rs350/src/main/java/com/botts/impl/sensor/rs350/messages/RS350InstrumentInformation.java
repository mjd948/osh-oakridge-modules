package com.botts.impl.sensor.rs350.messages;

public class RS350InstrumentInformation {
    public RS350InstrumentInformation(String manufacturerName, String identifier, String modelName, String classCode) {
        this.manufacturerName = manufacturerName;
        this.identifier = identifier;
        this.modelName = modelName;
        this.classCode = classCode;

    }

    String manufacturerName;
    String identifier;
    String modelName;
    String classCode;

    public String getManufacturerName() {
        return manufacturerName;
    }

    public String getIdentifier() {
        return identifier;
    }

    public String getModelName() {
        return modelName;
    }

    public String getClassCode() {
        return classCode;
    }

}
