---
layout: page
title: "Apache Zeppelin Interpreter REST API"
description: "This page contains Apache Zeppelin Interpreter REST API information."
group: usage/rest_api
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

# Apache Zeppelin Interpreter REST API

<div id="toc"></div>

## Overview
Apache Zeppelin provides several REST APIs for interaction and remote activation of zeppelin functionality.
All REST APIs are available starting with the following endpoint `http://[zeppelin-server]:[zeppelin-port]/api`. 
Note that Apache Zeppelin REST APIs receive or return JSON objects, it is recommended for you to install some JSON viewers such as [JSONView](https://chrome.google.com/webstore/detail/jsonview/chklaanhfefbnpoihckbnefhakgolnmc).

If you work with Apache Zeppelin and find a need for an additional REST API, please [file an issue or send us an email](http://zeppelin.apache.org/community.html).

## Interpreter REST API List

The role of registered interpreters, settings and interpreters group are described in [here](../interpreter/overview.html).

### List of registered interpreters

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```GET``` method returns all the registered interpreters available on the server.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td> 500 </td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{
  "status": "OK",
  "message": "",
  "body": {
    "md.md": {
      "name": "md",
      "group": "md",
      "className": "org.apache.zeppelin.markdown.Markdown",
      "properties": {},
      "path": "/zeppelin/interpreter/md"
    },
    "spark.spark": {
      "name": "spark",
      "group": "spark",
      "className": "org.apache.zeppelin.spark.SparkInterpreter",
      "properties": {
        "spark.executor.memory": {
          "name": "spark.executor.memory",
          "defaultValue": "1g",
          "description": "Executor memory per worker instance. ex) 512m, 32g",
          "type": "string"
        },
        "spark.cores.max": {
          "defaultValue": "",
          "description": "Total number of cores to use. Empty value uses all available core.",
          "type": "number"
        },
      },
      "path": "/zeppelin/interpreter/spark"
    },
    "spark.sql": {
      "name": "sql",
      "group": "spark",
      "className": "org.apache.zeppelin.spark.SparkSqlInterpreter",
      "properties": {
        "zeppelin.spark.maxResult": {
          "name": "zeppelin.spark.maxResult",
          "defaultValue": "1000",
          "description": "Max number of Spark SQL result to display.",
          "type": "number"
        }
      },
      "path": "/zeppelin/interpreter/spark"
    }
  }
}
```
</td>
    </tr>
  </table>

<br/>
### List of registered interpreter settings

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```GET``` method returns all the interpreters settings registered on the server.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/setting```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td> 500 </td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{
  "status": "OK",
  "message": "",
  "body": [
    {
      "id": "2AYUGP2D5",
      "name": "md",
      "group": "md",
      "properties": {
        "_empty_": ""
      },
      "interpreterGroup": [
        {
          "class": "org.apache.zeppelin.markdown.Markdown",
          "name": "md"
        }
      ],
      "dependencies": []
    },  
    {
      "id": "2AY6GV7Q3",
      "name": "spark",
      "group": "spark",
      "properties": {
        "spark.cores.max": {
          "name": "",
          "value": "spark.cores.max",
          "type": "number"
        },
        "spark.executor.memory": {
          "name": "spark.executor.memory",
          "value": "1g",
          "type": "string"
        }
      },
      "interpreterGroup": [
        {
          "class": "org.apache.zeppelin.spark.SparkInterpreter",
          "name": "spark"
        },
        {
          "class": "org.apache.zeppelin.spark.SparkSqlInterpreter",
          "name": "sql"
        }
      ],
      "dependencies": [
        {
          "groupArtifactVersion": "com.databricks:spark-csv_2.10:1.3.0"
        }
      ]
    }
  ]
}
```
</td>
    </tr>
  </table>
  
<br/>
### Get a registered interpreter setting by the setting id 

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```GET``` method returns a registered interpreter setting on the server.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/setting/[setting ID]```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td>
          400 if such interpreter setting id does not exist <br/>
          500 for any other errors
      </td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{
  "status": "OK",
  "message": "",
  "body": {
    "id": "2AYW25ANY",
    "name": "Markdown setting name",
    "group": "md",
    "properties": {
      "propname": {
        "name": "propname",
        "value": "propvalue",
        "type": "textarea"
      }
    },
    "interpreterGroup": [
      {
        "class": "org.apache.zeppelin.markdown.Markdown",
        "name": "md"
      }
    ],
    "dependencies": [
      {
        "groupArtifactVersion": "groupId:artifactId:version",
        "exclusions": [
          "groupId:artifactId"
        ]
      }
    ]
  }
}
```
</td>
    </tr>
  </table>

<br/>
### Create a new interpreter setting  

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```POST``` method adds a new interpreter setting using a registered interpreter to the server.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/setting```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td>
          400 if the input json is empty <br/>
          500 for any other errors
      </td>
    </tr>
    <tr>
      <td>Sample JSON input</td>
      <td markdown="block">

```json
{
  "name": "Markdown setting name",
  "group": "md",
  "properties": {
    "propname": {
      "name": "propname",
      "value": "propvalue",
      "type": "textarea"
  },
  "interpreterGroup": [
    {
      "class": "org.apache.zeppelin.markdown.Markdown",
      "name": "md"
    }
  ],
  "dependencies": [
    {
      "groupArtifactVersion": "groupId:artifactId:version",
      "exclusions": [
        "groupId:artifactId"
      ]
    }
  ]
}
```
</td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{
  "status": "OK",
  "message": "",
  "body": {
    "id": "2AYW25ANY",
    "name": "Markdown setting name",
    "group": "md",
    "properties": {
      "propname": {
        "name": "propname",
        "value": "propvalue",
        "type": "textarea"
    },
    "interpreterGroup": [
      {
        "class": "org.apache.zeppelin.markdown.Markdown",
        "name": "md"
      }
    ],
    "dependencies": [
      {
        "groupArtifactVersion": "groupId:artifactId:version",
        "exclusions": [
          "groupId:artifactId"
        ]
      }
    ]
  }
}
```
</td>
    </tr>
  </table>

<br/>
### Update an interpreter setting
  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```PUT``` method updates an interpreter setting with new properties.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/setting/[interpreter ID]```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td> 500 </td>
    </tr>
    <tr>
      <td>Sample JSON input</td>
      <td markdown="block">

```json
{
  "name": "Markdown setting name",
  "group": "md",
  "properties": {
    "propname": {
      "name": "propname",
      "value": "Otherpropvalue",
      "type": "textarea"
  },
  "interpreterGroup": [
    {
      "class": "org.apache.zeppelin.markdown.Markdown",
      "name": "md"
    }
  ],
  "dependencies": [
    {
      "groupArtifactVersion": "groupId:artifactId:version",
      "exclusions": [
        "groupId:artifactId"
      ]
    }
  ]
}
```
</td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{
  "status": "OK",
  "message": "",
  "body": {
    "id": "2AYW25ANY",
    "name": "Markdown setting name",
    "group": "md",
    "properties": {
      "propname": {
        "name": "propname",
        "value": "Otherpropvalue",
        "type": "textarea"
    },
    "interpreterGroup": [
      {
        "class": "org.apache.zeppelin.markdown.Markdown",
        "name": "md"
      }
    ],
    "dependencies": [
      {
        "groupArtifactVersion": "groupId:artifactId:version",
        "exclusions": [
          "groupId:artifactId"
        ]
      }
    ]
  }
}
```
</td>
    </tr>
  </table>

<br/>
### Delete an interpreter setting

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```DELETE``` method deletes an given interpreter setting.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/setting/[interpreter ID]```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td> Fail code</td>
      <td> 500 </td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{"status":"OK"}
```
</td>
    </tr>
  </table>


<br/>
### Restart an interpreter used by a note

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```PUT``` method restarts the given interpreter target used by a note. The target must be scoped or isolated to a user or note; use the global restart endpoint for a shared target.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/setting/restart/[interpreter ID]```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td>400, 401, 403, 404, 500</td>
    </tr>
    <tr>
      <td>Sample JSON input</td>
      <td markdown="block">

```json
{
  "noteId": "2AVQJVC8N"
}
```
</td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{"status":"OK"}
```
</td>
    </tr>
  </table>

The `noteId` field is required. Calls to this URL without it are rejected with
`400 Bad Request`; clients that previously used the URL for a global restart
must use the endpoint below.

<br/>
### Restart all interpreters for a setting

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```PUT``` method stops every running interpreter target for the given setting. Access is controlled by the deployment's Shiro URL rules for ```/api/interpreter/**```.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/restart/[interpreter ID]```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td>401, 403, 404</td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{"status":"OK"}
```
</td>
    </tr>
  </table>

<br/>
### Add a new repository for dependency resolving

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```POST``` method adds new repository.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/repository```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td> 500 </td>
    </tr>
    <tr>
      <td>Sample JSON input</td>
      <td markdown="block">

```json
{
  "id": "securecentral",
  "url": "https://repo1.maven.org/maven2",
  "snapshot": false
}
```
</td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
      <td markdown="block">

```json
{"status":"OK"}
```
</td>
    </tr>
  </table>

<br/>
### Delete a repository for dependency resolving

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```DELETE``` method delete repository with given id.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/repository/[repository ID]```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td> 500 </td>
    </tr>
  </table>
  
<br/>
### Get available types for property
  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```GET``` method returns available types for interpreter property.</td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/property/types```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td> 500 </td>
    </tr>
    <tr>
      <td>Sample JSON response</td>
        <td markdown="block">

```json
{
  "status": "OK",
  "body": [ "textarea", "string", ...
  ]
}            
```
</td>
    </tr>
  </table>  
  
<br/>
### Get interpreter settings metadata info

  <table class="table-configuration">
    <col width="200">
    <tr>
      <td>Description</td>
      <td markdown="span">This ```GET``` method returns interpreter settings metadata info. </td>
    </tr>
    <tr>
      <td>URL</td>
      <td markdown="span">```http://[zeppelin-server]:[zeppelin-port]/api/interpreter/metadata/[setting ID]```</td>
    </tr>
    <tr>
      <td>Success code</td>
      <td>200</td>
    </tr>
    <tr>
      <td>Fail code</td>
      <td> 500 </td>
    </tr>
  </table>
  
