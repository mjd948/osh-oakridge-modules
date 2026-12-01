package com.botts.impl.sensor.rs350.messages;

import com.botts.impl.utils.n42.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vast.swe.SWEHelper;
import org.vast.swe.helper.GeoPosHelper;

import javax.xml.datatype.Duration;
import java.util.Collections;
import java.util.List;


public class RS350Message {

    Logger logger = LoggerFactory.getLogger(RS350Message.class);

     RS350InstrumentInformation rs350InstrumentInformation;
     RS350InstrumentCharacteristics rs350InstrumentCharacteristics;
     RS350Item rs350Item;
     RS350LinEnergyCalibration rs350LinEnergyCalibration;
     RS350CmpEnergyCalibration rs350CmpEnergyCalibration;
     RS350BackgroundMeasurement rs350BackgroundMeasurement;
     RS350ForegroundMeasurement rs350ForegroundMeasurement;
     RS350DerivedData rs350DerivedData;
     RS350RadAlarm  rs350RadAlarm;
     Boolean radAlarmRecieved = false;


    public RS350Message(RadInstrumentDataType msg){


        SWEHelper help = new SWEHelper();
        GeoPosHelper geoPosHelper = new GeoPosHelper();
         geoPosHelper.createLocationVectorLatLon();


        // create Instrument Info
        RadInstrumentInformationType instrumentInfo = msg.getRadInstrumentInformation();
        if (instrumentInfo != null) {
            String classCode = instrumentInfo.getRadInstrumentClassCode() != null
                    ? instrumentInfo.getRadInstrumentClassCode().name()
                    : "";
            rs350InstrumentInformation = new RS350InstrumentInformation(
                    instrumentInfo.getRadInstrumentManufacturerName(),
                    instrumentInfo.getRadInstrumentIdentifier(),
                    instrumentInfo.getRadInstrumentModelName(),
                    classCode);

            // create Instrument Characteristics
            if (!instrumentInfo.getRadInstrumentCharacteristics().isEmpty()) {
                CharacteristicsType instrumentInfoChars = instrumentInfo.getRadInstrumentCharacteristics().get(0);
                try {
                    String deviceName = ((CharacteristicType) instrumentInfoChars.getCharacteristicOrCharacteristicGroup().get(0)).getCharacteristicValue();
                    String batteryCharge = ((CharacteristicType) instrumentInfoChars.getCharacteristicOrCharacteristicGroup().get(1)).getCharacteristicValue();
                    rs350InstrumentCharacteristics = new RS350InstrumentCharacteristics(deviceName, Double.parseDouble(batteryCharge));
                } catch (IndexOutOfBoundsException | NumberFormatException | ClassCastException | NullPointerException e) {
                    rs350InstrumentCharacteristics = null;
                }
            }
        }

        // create Item
        if (!msg.getRadItemInformation().isEmpty()
                && !msg.getRadItemInformation().get(0).getRadItemCharacteristics().isEmpty()) {
            CharacteristicsType itemInfoChars = msg.getRadItemInformation().get(0).getRadItemCharacteristics().get(0);
            try {
                String scanMode = ((CharacteristicType) itemInfoChars.getCharacteristicOrCharacteristicGroup().get(0)).getCharacteristicValue();
                String scanNumber = ((CharacteristicType) itemInfoChars.getCharacteristicOrCharacteristicGroup().get(1)).getCharacteristicValue();
                String scanTimeoutNumber = ((CharacteristicType) itemInfoChars.getCharacteristicOrCharacteristicGroup().get(2)).getCharacteristicValue();
                String analysisEnabled = ((CharacteristicType) itemInfoChars.getCharacteristicOrCharacteristicGroup().get(3)).getCharacteristicValue();
                rs350Item = new RS350Item(scanMode, Double.parseDouble(scanNumber), Double.parseDouble(scanTimeoutNumber), (Integer.parseInt(analysisEnabled)) != 0);
            } catch (IndexOutOfBoundsException | NumberFormatException | ClassCastException | NullPointerException e) {
                rs350Item = null;
            }
        }

        radAlarmRecieved = false;

        msg.getRadMeasurementOrRadMeasurementGroupOrEnergyCalibration().forEach(jaxbElement -> {

            Class<?> jaxbType = jaxbElement.getDeclaredType();
            logger.debug(jaxbType.toString());
            if (jaxbType == EnergyCalibrationType.class) {
                EnergyCalibrationType energyCalibrationType = (EnergyCalibrationType) jaxbElement.getValue();
                if (energyCalibrationType == null || energyCalibrationType.getId() == null) {
                    return;
                }
                switch (energyCalibrationType.getId()) {
                    case "LinEnCal":{
                         rs350LinEnergyCalibration = new RS350LinEnergyCalibration(energyCalibrationType.getCoefficientValues());
                    }
                        break;
                    case "CmpEnCal":{
                        rs350CmpEnergyCalibration = new RS350CmpEnergyCalibration(energyCalibrationType.getCoefficientValues());
                    }
                        break;
                    default: logger.debug("EnergyCalType ID: " + energyCalibrationType.getId());
                        break;
                }
            }
            else if (jaxbType == RadMeasurementType.class) {
                RadMeasurementType radMeasurementType = (RadMeasurementType) jaxbElement.getValue();
                if (radMeasurementType == null || radMeasurementType.getMeasurementClassCode() == null) {
                    return;
                }
                long startDateTime = radMeasurementType.getStartDateTime() != null
                        ? radMeasurementType.getStartDateTime().toGregorianCalendar().getTimeInMillis()
                        : System.currentTimeMillis();
                double realTimeDuration = durationToDouble(radMeasurementType.getRealTimeDuration());
                List<Double> linSpectrum = extractSpectrumChannels(radMeasurementType.getSpectrum(), 0);
                List<Double> cmpSpectrum = extractSpectrumChannels(radMeasurementType.getSpectrum(), 1);
                Double gammaGross = extractGrossCount(radMeasurementType.getGrossCounts(), 0);
                Double neutronGross = extractGrossCount(radMeasurementType.getGrossCounts(), 1);

                switch (radMeasurementType.getMeasurementClassCode().value()) {
                    case "Background": {
                        rs350BackgroundMeasurement = new RS350BackgroundMeasurement(
                                radMeasurementType.getMeasurementClassCode().name(),
                                startDateTime,
                                realTimeDuration,
                                linSpectrum,
                                cmpSpectrum,
                                gammaGross,
                                neutronGross);
                    }
                    break;
                    case "Foreground": {

                        Double lat = 0.0;
                        Double lon = 0.0;
                        Double elv = 0.0;
                        try {
                            if (radMeasurementType.getRadInstrumentState() != null
                                    && radMeasurementType.getRadInstrumentState().getStateVector() != null
                                    && radMeasurementType.getRadInstrumentState().getStateVector().getGeographicPoint() != null
                                    && radMeasurementType.getRadInstrumentState().getStateVector().getGeographicPoint().getLongitudeValue() != null) {
                                GeographicPointType geo = radMeasurementType.getRadInstrumentState().getStateVector().getGeographicPoint();
                                lat = geo.getLatitudeValue().getValue().doubleValue();
                                lon = geo.getLongitudeValue().getValue().doubleValue();
                                elv = geo.getElevationValue() != null ? geo.getElevationValue().doubleValue() : 0.0;
                            }
                        } catch (NullPointerException e) {
                            lat = 0.0;
                            lon = 0.0;
                            elv = 0.0;
                        }
                        Double doseRate = extractDoseRate(radMeasurementType.getDoseRate());
                        rs350ForegroundMeasurement = new RS350ForegroundMeasurement(
                                radMeasurementType.getMeasurementClassCode().name(),
                                startDateTime,
                                realTimeDuration,
                                linSpectrum,
                                cmpSpectrum,
                                gammaGross,
                                neutronGross,
                                doseRate,
                                lat,
                                lon,
                                elv);
                    }
                    break;
                    default:
                        logger.debug("Measurement Class Code: " + radMeasurementType.getMeasurementClassCode().value());

                }

            }
            else if (jaxbType == DerivedDataType.class){
                DerivedDataType derivedDataType = (DerivedDataType) jaxbElement.getValue();
                if (derivedDataType == null) {
                    return;
                }
                String remark = !derivedDataType.getRemark().isEmpty() ? derivedDataType.getRemark().get(0) : "";
                String classCode = derivedDataType.getMeasurementClassCode() != null
                        ? derivedDataType.getMeasurementClassCode().name()
                        : "";
                long startDateTime = derivedDataType.getStartDateTime() != null
                        ? derivedDataType.getStartDateTime().toGregorianCalendar().getTimeInMillis()
                        : System.currentTimeMillis();
                rs350DerivedData = new RS350DerivedData(
                        remark,
                        classCode,
                        startDateTime,
                        durationToDouble(derivedDataType.getRealTimeDuration()));

            }
            else if (jaxbType == AnalysisResultsType.class && !radAlarmRecieved){
                AnalysisResultsType analysisResultsType = (AnalysisResultsType) jaxbElement.getValue();
                if (analysisResultsType == null) {
                    return;
                }
                analysisResultsType.getRadAlarm().forEach(radAlarmType -> {
                    if (radAlarmType != null) {
                        String category = radAlarmType.getRadAlarmCategoryCode() != null
                                ? radAlarmType.getRadAlarmCategoryCode().value()
                                : "Unknown";
                        rs350RadAlarm = new RS350RadAlarm(category, radAlarmType.getRadAlarmDescription());
                        radAlarmRecieved = true;
                    }
                });
            }
            else {
                //logger.debug(jaxbType.toString());
            }
        });
    }

    private static List<Double> extractSpectrumChannels(List<SpectrumType> spectra, int index) {
        if (spectra == null || index < 0 || index >= spectra.size()) {
            return Collections.emptyList();
        }
        SpectrumType spectrum = spectra.get(index);
        if (spectrum == null || spectrum.getChannelData() == null || spectrum.getChannelData().getValue() == null) {
            return Collections.emptyList();
        }
        return spectrum.getChannelData().getValue();
    }

    private static Double extractGrossCount(List<GrossCountsType> grossCounts, int index) {
        if (grossCounts == null || index < 0 || index >= grossCounts.size()) {
            return 0.0;
        }
        GrossCountsType gc = grossCounts.get(index);
        if (gc == null || gc.getCountData() == null || gc.getCountData().isEmpty()) {
            return 0.0;
        }
        Double count = gc.getCountData().get(0);
        return count != null ? count : 0.0;
    }

    private static Double extractDoseRate(List<DoseRateType> doseRates) {
        if (doseRates == null || doseRates.isEmpty()) {
            return 0.0;
        }
        DoseRateType dr = doseRates.get(0);
        if (dr == null || dr.getDoseRateValue() == null) {
            return 0.0;
        }
        return dr.getDoseRateValue().getValue();
    }

    private static double durationToDouble(Duration duration) {
        if (duration == null) {
            return 0.0;
        }
        return duration.multiply(1000).getSeconds() / 1000.0;
    }

    public RS350InstrumentInformation getRs350InstrumentInformation(){
        return rs350InstrumentInformation;
    }

    public RS350InstrumentCharacteristics getRs350InstrumentCharacteristics() {
        return rs350InstrumentCharacteristics;
    }

    public RS350Item getRs350Item() {
        return rs350Item;
    }

    public RS350LinEnergyCalibration getRs350LinEnergyCalibration() {
        return rs350LinEnergyCalibration;
    }

    public RS350CmpEnergyCalibration getRs350CmpEnergyCalibration() {
        return rs350CmpEnergyCalibration;
    }

    public RS350BackgroundMeasurement getRs350BackgroundMeasurement() {
        return rs350BackgroundMeasurement;
    }

    public RS350ForegroundMeasurement getRs350ForegroundMeasurement() {
        return rs350ForegroundMeasurement;
    }

    public RS350DerivedData getRs350DerivedData() {
        return rs350DerivedData;
    }

    public RS350RadAlarm getRs350RadAlarm() {
        return rs350RadAlarm;
    }
}
