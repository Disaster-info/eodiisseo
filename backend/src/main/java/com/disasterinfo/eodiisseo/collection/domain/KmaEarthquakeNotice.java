package com.disasterinfo.eodiisseo.collection.domain;

/** Published KMA report category and explicit domestic-impact wording. */
public final class KmaEarthquakeNotice {
    private KmaEarthquakeNotice(){}

    public static String scope(String category){
        return switch(category){case "2"->"FOREIGN";case "3"->"DOMESTIC";default->"UNKNOWN";};
    }

    public static String impact(String remark){
        String text=remark.stripLeading();
        if(text.matches("(?s)^국내\\s*영향\\s*없음(?:\\.|\\R|$).*"))return "EXPLICITLY_NONE";
        if(text.matches("(?s)^국내\\s*영향\\s*있음(?:\\.|\\R|$).*"))return "EXPLICITLY_REPORTED";
        return "UNKNOWN";
    }
}
