---
layout: page
title: "Zeppelin-Context"
description: "The Zeppelin-Context is a system-wide container for a variety of user-specific settings and parameters that are accessible across notebooks, cells, and interpreters."
group: usage/other_features
---
<!--
Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
-->
{% include JB/setup %}

# Zeppelin-Context

<div id="toc"></div>

The zeppelin-context is a system-wide container for common utility functions and
user-specific data. It implements functions for data input, data display, etc. that are
often needed but are not uniformly available in all interpreters.
Its single per-user instance is accessible across all of the user's notebooks and cells,
enabling data exchange between cells - even in different notebooks.
But the way in which the zeppelin-context is used, and the functionality available differs
depending on whether or not the associated interpreter is based on a programming language.
Details of how the zeppelin-context is used for different purposes and in different
environments is described below.

## Usage in Programming Language Cells

In many programming-language interpreters (e.g. Apache Spark and Python) the zeppelin-context is available
as a predefined variable `z` that can be used by directly invoking its methods.
The methods available on the `z` object are described below.
Other interpreters based on programming languages. also provide the predefined variable `z`.

### Exploring Spark DataFrames
In the Apache Spark interpreter, the zeppelin-context provides a `show` method, which, 
using Zeppelin's `table` feature, can be used to nicely display a Spark DataFrame:

```scala
df = spark.read.csv('/path/to/csv')
z.show(df)
```

This display functionality using the `show` method is planned to be extended uniformly to 
other interpreters that can access the `z` object (Flink already support to show table too).

### Object Exchange
`ZeppelinContext` extends map and it's shared between the Apache Spark and Python environments.
So you can put some objects using Scala (in an Apache Spark cell) and read it from Python, and vice versa.

`z.put` always stores the original non-null object in the local interpreter process. A `z.get`
from the same process returns that object directly. When the owner and requester are different
interpreter processes, the response uses a data-only contract. The supported values are:

* `null`, `String`, and the Java primitive wrappers (`Boolean`, `Character`, `Byte`, `Short`,
  `Integer`, `Long`, `Float`, and `Double`)
* primitive arrays; and arrays whose declared leaf component is `Object` or one of the concrete
  supported classes in this list, provided every element recursively uses only supported values.
  Arrays declared with another interface or superclass, such as `Serializable[]` or
  `Comparable[]`, are not supported even when their current elements would be
* table values used by Zeppelin (`ColumnDef`, `ColumnDef.TYPE`, and `Row`)
* Zeppelin `Resource` and `ResourceId` handles; table iteration uses these handles for
  `columns`, `rows`, `hasNext`, and `next`

Java collection implementations and arbitrary `Serializable` classes are local objects, not
cross-process response values. Remote method dispatch is likewise limited to the parameter-free
`TableData.columns`, `TableData.rows`, `Iterator.hasNext`, and `Iterator.next` operations; other
methods can only be invoked while the resource is local to the caller. An actual null remote value
is explicitly encoded and returns
`null`; a missing or empty legacy response is rejected. A non-serializable
value, unsupported response type, serialization or reflection failure, timeout, or over-limit
response fails the remote operation explicitly with the same generic remote error. Boundary logs
record only the operation category, not response values or exception details.

This is a remote-only behavioral compatibility change; local values and local method calls are
unchanged. Before a coordinated server and interpreter restart, migrate remote collection and
custom-serializable payloads to the supported arrays or table rows, and replace arbitrary remote
method calls with the documented table and iterator operations.

The complete Thrift response message—not only each string or binary field—is limited to 8 MiB,
with cumulative field, container-element, and nesting budgets. Binary and string lengths consume
that budget before allocation. The decoded value is separately limited to depth 32, 50,000 object
references, 50,000 reference-array slots and graph edges, 4 MiB of primitive-array payload,
100,000 visited values, an independent 4 MiB limit for decoded string data measured as standard
UTF-8, a separate 4 MiB limit for Java serialization string payloads measured as modified UTF-8,
and an estimated 16 MiB for the decoded value plus its defensive copy. The string counters are
independent. The modified UTF-8 limit is not a standard UTF-8 measurement: `U+0000` counts as two
modified UTF-8 bytes instead of one, and a supplementary character counts as six bytes instead of
four. Primitive array elements are measured by byte width rather than as individual objects.
The consumer admits at most four concurrent response reads and decodes. The
central event server separately admits at most four response producers, holding each permit from
handler entry through serialization and the final transport flush so slow readers cannot retain
additional response graphs or buffers. Each complete encoded message is limited to 8 MiB; the
Java serialization payload reserves the maximum 40-byte strict-binary Thrift success envelope.
This bounds encoded buffers to 32 MiB on each side of the central boundary; the decoded and
defensive-copy heap budget is separate. Connecting, waiting for either response slot, and reading
the RPC all have deadlines. The accepted producer operation also has one deadline from argument
reads through the final response flush. Each resource-response connection carries one response
and is then closed, whether the operation succeeds or fails.

<div class="codetabs" markdown="block">
  <div data-lang="scala" markdown="1">

{% highlight scala %}
// Put/Get object from scala
%spark

val myObject = "hello"
z.put("objName", myObject)
z.get("objName")

{% endhighlight %}

  </div>
  <div data-lang="python" markdown="1">

{% highlight python %}
# Put/Get object from python
%spark.pyspark

val myObject = "hello"
z.put("objName", myObject)
myObject = z.get("objName")

# df is Python pandas DataFrame
# "table_name" must be table type. Currently only sql interpreter (%spark.sql or %jdbc) result is supported.
df = z.getAsDataFrame("table_name")
{% endhighlight %}

  </div>
</div>

The two user-level exchange patterns described below are:

* String Data
* Table Data

#### Share String Object

Here's one example we share one String object `maxAge` between Spark interpreter and jdbc interpreter.

```scala
%spark

z.put("maxAge", 83)
```

```sql
%jdbc(interpolate=true)

select * from bank where age = {maxAge}
```

<img src="{{BASE_PATH}}/assets/themes/zeppelin/img/docs-img/zeppelin_context_share_string.png" height="100%" width="100%">


#### Share Table Object
Here's one example we share one Table object between jdbc interpreter and python interpreter.

```sql
%jdbc(saveAs=bank)

select * from bank
```


```python
%python.ipython

%matplotlib inline

import warnings
warnings.filterwarnings("ignore")
from plotnine import ggplot, geom_histogram, aes, facet_wrap

bank = z.getAsDataFrame('bank')
(ggplot(bank, aes(x='age'))
```

<img src="{{BASE_PATH}}/assets/themes/zeppelin/img/docs-img/zeppelin_context_share_table.png" height="100%" width="100%">



### Form Creation

`ZeppelinContext` provides functions for creating forms.
In Scala and Python environments, you can create forms programmatically.
<div class="codetabs" markdown="block">
  <div data-lang="scala" markdown="1">

{% highlight scala %}
%spark

/* Create text input form */
z.input("input_1")

/* Create text input form with default value */
z.input("input_2", "defaultValue")

/* Create select form */
z.select("select_1", Seq(("option1", "option1DisplayName"),
                         ("option2", "option2DisplayName")))

/* Create select form with default value*/
z.select("select_2", "option1", Seq(("option1", "option1DisplayName"),
                                    ("option2", "option2DisplayName")))
{% endhighlight %}

  </div>
  <div data-lang="python" markdown="1">

{% highlight python %}
%spark.pyspark

# Create text input form
z.input("input_1")

# Create text input form with default value
z.input("input_2", "defaultValue")

# Create select form
z.select("select_1", [("option1", "option1DisplayName"),
                      ("option2", "option2DisplayName")])

# Create select form with default value
z.select("select_2", [("option1", "option1DisplayName"),
                      ("option2", "option2DisplayName")], "option1")
{% endhighlight %}

  </div>
</div>

Patterns of the form ${ ... } are used to dynamically create additional HTML elements
for requesting user input (that replaces the corresponding pattern in the paragraph text). 
Currently only [text](https://developer.mozilla.org/en-US/docs/Web/HTML/Element/input/text), 
[select](https://developer.mozilla.org/en-US/docs/Web/HTML/Element/select) with 
[options](https://developer.mozilla.org/en-US/docs/Web/HTML/Element/option), and 
[checkbox](https://developer.mozilla.org/en-US/docs/Web/HTML/Element/input/checkbox) are supported.

Dynamic forms are described in detail here: [Dynamic Form](../dynamic_form/intro.html).

In sql environment, you can create dynamic form in simple template.

```sql
%spark.sql

select * from ${table=defaultTableName} where text like '%${search}%'
```

To learn more about dynamic form, checkout [Dynamic Form](../dynamic_form/intro.html).


## Usage with Embedded Commands

In certain interpreters (see table below) zeppelin-context features may be invoked by embedding 
command strings into the paragraph text. Such embedded command strings are used to invoke 
dynamic-forms and object-interpolation as described below. 

|             Interpreters that use Embedded Commands               |
|-------------------------------------------------------------------|
|spark.sql (\*), bigquery, cassandra, elasticsearch, file, hbase, jdbc (\*), livy, markdown, neo4j, python, shell (\*), zengine |

Dynamic forms are available in all of the interpreters in the table above, 
but object interpolation is only available in a small, but growing, list of interpreters 
(marked with an asterisk in the table above).
Both these zeppelin-context features are described below.

### Object Interpolation
Some interpreters can interpolate object values from `z` into the paragraph text by using the
`{variable-name}` syntax. The value of any object previously `put` into `z` can be
interpolated into a paragraph text by using such a pattern containing the object's name.
The following example shows one use of this facility:

#### In Scala cell:

```scala
%spark

z.put("minAge", 35)
```

#### In later SQL cell:

```sql
%spark.sql 

select * from members where age >= {minAge}
```

The interpolation of a `{var-name}` pattern is performed only when `z` contains an object with the specified name.
But the pattern is left unchanged if the named object does not exist in `z`.
Further, all `{var-name}` patterns within the paragraph text must be translatable for any interpolation to occur --
translation of only some of the patterns in a paragraph text is never done.

In some situations, it is necessary to use { and } characters in a paragraph text without invoking the
object interpolation mechanism. For these cases an escaping mechanism is available --
doubled braces {{ and }} should be used. The following example shows the use of {{ and }} for passing a
regular expression containing just { and } into the paragraph text.

```sql
%spark.sql 
{% raw %}
select * from members where name rlike '[aeiou]{{3}}'
{% endraw %}
```

To summarize, patterns of the form `{var-name}` within the paragraph text will be interpolated only if a predefined
object of the specified name exists. Additionally, all such patterns within the paragraph text should also
be translatable for any interpolation to occur. Patterns of the form {% raw %} `{{any-text}}` {% endraw %} are translated into `{any-text}`.
These translations are performed only when all occurrences of `{`, `}`, {% raw %} `{{`, and `}}`{% endraw %} in the paragraph text conform
to one of the two forms described above. Paragraph text containing `{` and/or `}` characters used in any other way
(than `{var-name}` and {% raw %} `{{any-text}}` {% endraw %} ) is used as-is without any changes.
No error is flagged in any case. This behavior is identical to the implementation of a similar feature in
Jupyter's shell invocation using the `!` magic command.

This feature is disabled by default, and must be explicitly turned on for each interpreter independently
by setting the value of an interpreter-specific property to `true`.
Consult the _Configuration_ section of each interpreter's documentation
to find out if object interpolation is implemented, and the name of the parameter that must be set to `true` to
enable the feature. The name of the parameter used to enable this feature is different for each interpreter.
For example, the SparkSQL and Shell interpreters use the parameter names `zeppelin.spark.sql.interpolation` and
`zeppelin.shell.interpolation` respectively.

At present only the SparkSQL, JDBC, and Shell interpreters support object interpolation.

### Interpreter-Specific Functions

Some interpreters use a subclass of `BaseZepplinContext` augmented with interpreter-specific functions.
Such interpreter-specific functions are described within each interpreter's documentation.


