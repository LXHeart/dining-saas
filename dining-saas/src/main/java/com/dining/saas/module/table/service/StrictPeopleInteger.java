package com.dining.saas.module.table.service;
import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
public class StrictPeopleInteger extends JsonDeserializer<Integer> {
    @Override public Integer deserialize(JsonParser p, DeserializationContext c) throws IOException {
        if (!p.hasToken(JsonToken.VALUE_NUMBER_INT))
            throw com.fasterxml.jackson.databind.exc.InvalidFormatException.from(p,"人数必须是整数",p.getText(),Integer.class);
        return p.getIntValue();
    }
}
