package ru.mydream.em63.model;

/** Описание параметра машины из ответа на команду GETID. */
public final class ParameterInfo {

    private final String name;
    private final String dataType;
    private final int integerDigits;
    private final int fractionalDigits;
    private final boolean writable;
    private final String unit;
    private final String description;

    public ParameterInfo(String name,
                         String dataType,
                         int integerDigits,
                         int fractionalDigits,
                         boolean writable,
                         String unit,
                         String description) {
        this.name = name;
        this.dataType = dataType;
        this.integerDigits = integerDigits;
        this.fractionalDigits = fractionalDigits;
        this.writable = writable;
        this.unit = unit;
        this.description = description;
    }

    public String getName() {
        return name;
    }

    public String getDataType() {
        return dataType;
    }

    public int getIntegerDigits() {
        return integerDigits;
    }

    public int getFractionalDigits() {
        return fractionalDigits;
    }

    public boolean isWritable() {
        return writable;
    }

    public String getUnit() {
        return unit;
    }

    public String getDescription() {
        return description;
    }

    public boolean isNumeric() {
        return "N".equalsIgnoreCase(dataType);
    }

    @Override
    public String toString() {
        return name + " (" + dataType + ", " + unit + ")";
    }
}
