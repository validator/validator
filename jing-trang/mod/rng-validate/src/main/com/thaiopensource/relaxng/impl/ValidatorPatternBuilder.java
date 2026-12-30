package com.thaiopensource.relaxng.impl;

import com.thaiopensource.xml.util.Name;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

public class ValidatorPatternBuilder extends PatternBuilder {
  private static final int MAX_PATTERNS = 50000;

  private final PatternInterner schemaInterner;
  private Map patternMemoMap = new HashMap();
  private int maxPatterns;
  private final Map<String, Name> unknownNames = new HashMap<String, Name>();
  private final PatternFunction endAttributesFunction;
  private final PatternFunction ignoreMissingAttributesFunction;
  private final PatternFunction endTagDerivFunction;
  private final PatternFunction mixedTextDerivFunction;
  private final PatternFunction textOnlyFunction;
  private final PatternFunction recoverAfterFunction;
  private final PatternFunction dataDerivTypeFunction;

  private final Map choiceMap = new HashMap();
  private final PatternFunction removeChoicesFunction = new RemoveChoicesFunction();
  private final PatternFunction noteChoicesFunction = new NoteChoicesFunction();

  private class NoteChoicesFunction extends AbstractPatternFunction {
    public Object caseOther(Pattern p) {
      choiceMap.put(p, p);
      return null;
    }

    public Object caseChoice(ChoicePattern p) {
      p.getOperand1().apply(this);
      p.getOperand2().apply(this);
      return null;
    }
  }

  private class RemoveChoicesFunction extends AbstractPatternFunction {
    public Object caseOther(Pattern p) {
      if (choiceMap.get(p) != null)
        return notAllowed;
      return p;
    }

    public Object caseChoice(ChoicePattern p) {
      Pattern p1 = p.getOperand1().applyForPattern(this);
      Pattern p2 = p.getOperand2().applyForPattern(this);
      if (p1 == p.getOperand1() && p2 == p.getOperand2())
        return p;
      if (p1 == notAllowed)
        return p2;
      if (p2 == notAllowed)
        return p1;
      Pattern p3 = new ChoicePattern(p1, p2);
      return interner.intern(p3);
    }
  }

  public ValidatorPatternBuilder(PatternBuilder builder) {
    super(builder);
    schemaInterner = builder.interner;
    maxPatterns = interner.size() + MAX_PATTERNS;
    endAttributesFunction = new EndAttributesFunction(this);
    ignoreMissingAttributesFunction = new IgnoreMissingAttributesFunction(this);
    endTagDerivFunction = new EndTagDerivFunction(this);
    mixedTextDerivFunction = new MixedTextDerivFunction(this);
    textOnlyFunction = new TextOnlyFunction(this);
    recoverAfterFunction = new RecoverAfterFunction(this);
    dataDerivTypeFunction = new DataDerivTypeFunction(this);
  }

  /**
   * Returns one and the same name for all names that every name class in the
   * schema treats alike. Otherwise, a document could make each PatternMemo
   * store any number of names.
   */
  Name getMemoName(Name name) {
    if (schemaVocabulary.containsName(name))
      return name;
    String ns = name.getNamespaceUri();
    if (!schemaVocabulary.containsNamespaceUri(ns))
      ns = null;
    Name memoName = unknownNames.get(ns);
    if (memoName == null) {
      memoName = name;
      unknownNames.put(ns, memoName);
    }
    return memoName;
  }

  boolean isValueInSchema(DatatypeValue value) {
    return schemaVocabulary.containsValue(value);
  }

  PatternMemo getPatternMemo(Pattern p) {
    PatternMemo memo = (PatternMemo)patternMemoMap.get(p);
    if (memo == null) {
      memo = new PatternMemo(p, this);
      patternMemoMap.put(p, memo);
    }
    return memo;
  }

  /**
   * Forgets all patterns and memos other than those that the given memo needs,
   * once there are too many. Without that, a document could create any number
   * of them. Returns the memo to use in place of the given one.
   */
  PatternMemo limitPatterns(PatternMemo memo) {
    if (interner.size() < maxPatterns && patternMemoMap.size() < maxPatterns)
      return memo;
    patternMemoMap = new HashMap();
    interner.copy(schemaInterner);
    Deque<Pattern> pending = new ArrayDeque<Pattern>();
    pending.push(memo.getPattern());
    while (!pending.isEmpty()) {
      Pattern p = pending.pop();
      int size = interner.size();
      interner.intern(p);
      if (interner.size() == size)
        continue;
      if (p instanceof BinaryPattern) {
        pending.push(((BinaryPattern)p).getOperand1());
        pending.push(((BinaryPattern)p).getOperand2());
      }
      else if (p instanceof OneOrMorePattern)
        pending.push(((OneOrMorePattern)p).getOperand());
    }
    // In a deeply nested document, the needed patterns can be many.
    maxPatterns = 2 * interner.size() + MAX_PATTERNS;
    return getPatternMemo(memo.getPattern());
  }

  PatternFunction getEndAttributesFunction() {
    return endAttributesFunction;
  }

  PatternFunction getIgnoreMissingAttributesFunction() {
    return ignoreMissingAttributesFunction;
  }

  PatternFunction getEndTagDerivFunction() {
    return endTagDerivFunction;
  }

  PatternFunction getMixedTextDerivFunction() {
    return mixedTextDerivFunction;
  }

  PatternFunction getTextOnlyFunction() {
    return textOnlyFunction;
  }

  PatternFunction getRecoverAfterFunction() {
    return recoverAfterFunction;
  }

  PatternFunction getDataDerivTypeFunction() {
    return dataDerivTypeFunction;
  }

  Pattern makeAfter(Pattern p1, Pattern p2) {
    Pattern p = new AfterPattern(p1, p2);
    return interner.intern(p);
  }

  Pattern makeChoice(Pattern p1, Pattern p2) {
    if (p1 == p2)
      return p1;
    if (p1 == notAllowed)
      return p2;
    if (p2 == notAllowed)
      return p1;
    if (!(p1 instanceof ChoicePattern)) {
      if (p2.containsChoice(p1))
        return p2;
    }
    else if (!(p2 instanceof ChoicePattern)) {
      if (p1.containsChoice(p2))
        return p1;
    }
    else {
      p1.apply(noteChoicesFunction);
      p2 = p2.applyForPattern(removeChoicesFunction);
      if (choiceMap.size() > 0)
        choiceMap.clear();
    }
    if (p1 instanceof AfterPattern && p2 instanceof AfterPattern) {
      AfterPattern ap1 = (AfterPattern)p1;
      AfterPattern ap2 = (AfterPattern)p2;
      if (ap1.getOperand1() == ap2.getOperand1())
        return makeAfter(ap1.getOperand1(), makeChoice(ap1.getOperand2(), ap2.getOperand2()));
      if (ap1.getOperand1() == notAllowed)
        return ap2;
      if (ap2.getOperand1() == notAllowed)
        return ap1;
      if (ap1.getOperand2() == ap2.getOperand2())
        return makeAfter(makeChoice(ap1.getOperand1(), ap2.getOperand1()), ap1.getOperand2());
    }
    return super.makeChoice(p1, p2);
  }
}
