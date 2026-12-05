package io.github.vadimbabich.workspace.folders;

import java.beans.PropertyEditorSupport;
import java.util.List;

// Spring splits a lone query value on commas when it binds a list. A metadata value may hold commas, so each value
// stays whole; repeating the parameter is how a request names several pairs.
class WholeQueryValues extends PropertyEditorSupport {

  @Override
  public void setAsText(String queryValue) {
    setValue(List.of(queryValue));
  }
}
