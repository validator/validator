package com.thaiopensource.relaxng.impl;

import com.thaiopensource.xml.util.Name;

import java.util.HashSet;
import java.util.Set;

/**
 * The names, the namespaces, and the values that the patterns of a schema mention.
 */
class SchemaVocabulary implements NameClassVisitor {
  private final Set<Name> names = new HashSet<Name>();
  private final Set<String> namespaceUris = new HashSet<String>();
  private final Set<DatatypeValue> values = new HashSet<DatatypeValue>();

  void addValue(DatatypeValue value) {
    values.add(value);
  }

  boolean containsValue(DatatypeValue value) {
    return values.contains(value);
  }

  boolean containsName(Name name) {
    return names.contains(name);
  }

  boolean containsNamespaceUri(String ns) {
    return namespaceUris.contains(ns);
  }

  public void visitChoice(NameClass nc1, NameClass nc2) {
    nc1.accept(this);
    nc2.accept(this);
  }

  public void visitNsName(String ns) {
    namespaceUris.add(ns);
  }

  public void visitNsNameExcept(String ns, NameClass nc) {
    namespaceUris.add(ns);
    nc.accept(this);
  }

  public void visitAnyName() {
  }

  public void visitAnyNameExcept(NameClass nc) {
    nc.accept(this);
  }

  public void visitName(Name name) {
    names.add(name);
  }

  public void visitNull() {
  }

  public void visitError() {
  }
}
