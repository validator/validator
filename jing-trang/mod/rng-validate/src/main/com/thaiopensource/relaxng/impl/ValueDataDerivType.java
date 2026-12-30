package com.thaiopensource.relaxng.impl;

import org.relaxng.datatype.Datatype;
import org.relaxng.datatype.ValidationContext;

import java.util.HashMap;
import java.util.Map;

class ValueDataDerivType extends DataDerivType {
  private final Datatype dt;
  private PatternMemo validValueNotInSchema;
  private Map valueTable;

  ValueDataDerivType(Datatype dt) {
    this.dt = dt;
  }

  DataDerivType copy() {
    return new ValueDataDerivType(dt);
  }

  PatternMemo dataDeriv(ValidatorPatternBuilder builder, Pattern p, String str, ValidationContext vc) {
    Object value = dt.createValue(str, vc);
    // createValue() can return a value for a string that isn't valid. The result for such a string isn't memoized,
    // since computing it also tells the validator why the string isn't valid.
    if (value == null || !dt.isValid(str, vc))
      return super.dataDeriv(builder, p, str, vc);
    else {
      DatatypeValue dtv = new DatatypeValue(value, dt);
      if (!builder.isValueInSchema(dtv)) {
        if (validValueNotInSchema == null)
          validValueNotInSchema = super.dataDeriv(builder, p, str, vc);
        return validValueNotInSchema;
      }
      if (valueTable == null)
        valueTable = new HashMap();
      PatternMemo tem = (PatternMemo)valueTable.get(dtv);
      if (tem == null) {
        tem = super.dataDeriv(builder, p, str, vc);
        valueTable.put(dtv, tem);
      }
      return tem;
    }
  }

  DataDerivType combine(DataDerivType ddt) {
    if (ddt instanceof ValueDataDerivType) {
      if (((ValueDataDerivType)ddt).dt == this.dt)
        return this;
      else
        return InconsistentDataDerivType.getInstance();
    }
    else
      return ddt.combine(this);
  }

  Datatype getDatatype() {
    return dt;
  }
}
