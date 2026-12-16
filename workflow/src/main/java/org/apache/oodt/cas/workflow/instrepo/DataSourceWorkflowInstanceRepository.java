/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */


package org.apache.oodt.cas.workflow.instrepo;

//OODT imports
import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.exceptions.InstanceRepositoryException;
import org.apache.oodt.cas.workflow.util.DbStructFactory;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Vector;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.sql.DataSource;

//JDK imports

/**
 * @author mattmann
 * @version $Revision$
 * 
 * <p>
 * A {@link WorkflowInstanceRepository} that persists {@link WorkflowInstance}s
 * to a JDBC-accessible DBMS.
 * </p>.
 */
public class DataSourceWorkflowInstanceRepository extends
        AbstractPaginatibleInstanceRepository {

    /* our data source */
    private DataSource dataSource = null;

    /* our log stream */
    private static final Logger LOG = Logger
            .getLogger(DataSourceWorkflowInstanceRepository.class.getName());

    /**
     * The metadata row that holds an instance's parent, which the tables have
     * no column for. It is never part of the shared context: it is taken out
     * when an instance is read, left alone when one is updated, and ignored
     * in a context that has it.
     */
    static final String PARENT_KEY =
        "org.apache.oodt.cas.workflow.parentInstanceId";

    /* should we quote fields or not */
    private boolean quoteFields = false;

    /** Whether this database has the column; see hasWaitingOnColumn. */
    private Boolean waitingOnColumn = null;

    /**
     * Whether the instance table can record why an instance is waiting.
     *
     * <p>
     * Asked of the database rather than assumed, so a deployment whose schema
     * predates the column keeps working and simply does not record the
     * reason. The alternative is an INSERT that names a column that is not
     * there, which fails every write on a deployment that has not run a
     * migration -- a hard stop in exchange for a field that is only ever
     * additional information.
     * </p>
     */
    private synchronized boolean hasWaitingOnColumn() {
        if (waitingOnColumn != null) {
            return waitingOnColumn.booleanValue();
        }
        waitingOnColumn = Boolean.FALSE;
        Connection conn = null;
        ResultSet columns = null;
        try {
            conn = dataSource.getConnection();
            DatabaseMetaData meta = conn.getMetaData();
            for (String table : new String[] { "workflow_instances",
                    "WORKFLOW_INSTANCES" }) {
                columns = meta.getColumns(null, null, table, null);
                while (columns.next()) {
                    if ("waiting_on".equalsIgnoreCase(
                            columns.getString("COLUMN_NAME"))) {
                        waitingOnColumn = Boolean.TRUE;
                    }
                }
                columns.close();
                columns = null;
                if (waitingOnColumn.booleanValue()) {
                    break;
                }
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Unable to read the instance table's "
                + "columns: " + e.getMessage() + "; the reason an instance is "
                + "waiting will not be recorded");
        } finally {
            if (columns != null) {
                try {
                    columns.close();
                } catch (SQLException ignored) {
                }
            }
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                }
            }
        }
        return waitingOnColumn.booleanValue();
    }

    public DataSourceWorkflowInstanceRepository(DataSource ds,
            boolean quoteFields, int pageSize) {
        this.dataSource = ds;
        this.quoteFields = quoteFields;
        this.pageSize = pageSize;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.engine.WorkflowInstanceRepository#addWorkflowInstance(org.apache.oodt.cas.workflow.structs.WorkflowInstance)
     */
    public synchronized void addWorkflowInstance(WorkflowInstance wInst)
            throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        PreparedStatement insert = null;
        ResultSet rs = null;

        try {
            conn = dataSource.getConnection();
            conn.setAutoCommit(false);
            statement = conn.createStatement();

            String startWorkflowSql;
            String taskIdField;
            String workflowIdField;

            // quoteFields decided whether to wrap these in quotes for the SQL
            // literal. They are bound parameters now, so the driver decides
            // how to render them and adding quotes here would store them.
            // The task it is on. An instance that has not been given one yet is
            // recorded as being on its first.
            taskIdField = wInst.getCurrentTaskId() != null
                    ? wInst.getCurrentTaskId()
                    : wInst.getWorkflow().getTasks().get(0).getTaskId();
            workflowIdField = wInst.getWorkflow().getId();

            startWorkflowSql = "INSERT INTO workflow_instances "
                    + "(workflow_instance_status, workflow_id, current_task_id,"
                    + "start_date_time, end_date_time, current_task_start_date_time,"
                    + "current_task_end_date_time, priority, times_blocked"
                    + (hasWaitingOnColumn() ? ", waiting_on) " : ") ")
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?"
                    + (hasWaitingOnColumn() ? ", ?)" : ")");

            // Bound, not concatenated: an apostrophe in any of these closed
            // the literal it sat in and took the statement with it.
            LOG.log(Level.FINE, "sql: Executing: " + startWorkflowSql);
            insert = conn.prepareStatement(startWorkflowSql,
                    Statement.RETURN_GENERATED_KEYS);
            insert.setString(1, wInst.getStatus());
            insert.setString(2, workflowIdField);
            insert.setString(3, taskIdField);
            insert.setString(4, wInst.getStartDateTimeIsoStr());
            insert.setString(5, wInst.getEndDateTimeIsoStr());
            insert.setString(6, wInst.getCurrentTaskStartDateTimeIsoStr());
            insert.setString(7, wInst.getCurrentTaskEndDateTimeIsoStr());
            insert.setDouble(8, wInst.getPriority().getValue());
            insert.setInt(9, wInst.getTimesBlocked());
            if (hasWaitingOnColumn()) {
                insert.setString(10, wInst.getWaitingOn());
            }
            insert.execute();

            // The id comes back from the insert that generated it.
            //
            // It used to be read with SELECT MAX(workflow_instance_id), which
            // is the id of whichever row happens to be highest at that
            // moment, so two writers racing each other were handed the same
            // one and each went on to attach its metadata to the other's
            // instance. The synchronized block around it did nothing about
            // that: it locked on a String constant, which the JVM interns, so
            // every repository in the process contended on one lock and none
            // of them excluded a second process.
            String workflowInstId = "";
            rs = insert.getGeneratedKeys();
            if (rs != null && rs.next()) {
                workflowInstId = String.valueOf(rs.getInt(1));
            }
            if (workflowInstId.isEmpty()) {
                throw new InstanceRepositoryException(
                    "The database returned no id for the workflow instance it "
                    + "just stored; the workflow_instances table needs an "
                    + "identity column, as the shipped workflow.sql now "
                    + "declares");
            }

            // With the instance, so that it is never stored without it.
            if (wInst.getParentInstanceId() != null) {
                addParent(conn, workflowInstId, wInst.getParentInstanceId());
            }

            conn.commit();
            wInst.setId(workflowInstId);

            // now add its metadata
            addWorkflowInstanceMetadata(wInst);
        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING, "Exception starting workflow. Message: "
                    + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback startWorkflow transaction. Message: "
                                + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignore) {
                }

            }

            if (insert != null) {
                try {
                    insert.close();
                } catch (SQLException ignore) {
                }
            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

    }
    

    @Override
    public synchronized boolean clearWorkflowInstances() throws InstanceRepositoryException {
      Connection conn = null;
      Statement statement = null;

      try {
          conn = dataSource.getConnection();
          conn.setAutoCommit(false);
          statement = conn.createStatement();
          
          String deleteSql = "DELETE FROM workflow_instances";
          
          LOG.log(Level.FINE, "deleteSql: Executing: "
                  + deleteSql);
          statement.execute(deleteSql);
          conn.commit();

      } catch (Exception e) {
          LOG.log(Level.SEVERE, e.getMessage());
          LOG.log(Level.WARNING,
                  "Exception deleting all workflow instances. Message: "
                          + e.getMessage());
          try {
              if (conn != null) {
                  conn.rollback();
              }
          } catch (SQLException e2) {
              LOG.log(Level.SEVERE,
                      "Unable to rollback delete workflow instances "
                              + "transaction. Message: " + e2.getMessage());
          }
          throw new InstanceRepositoryException(e.getMessage());
      } finally {
          if (statement != null) {
              try {
                  statement.close();
              } catch (SQLException ignore) {
              }

          }

          if (conn != null) {
              try {
                  conn.close();

              } catch (SQLException ignore) {
              }

          }
      }
      return true;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.engine.WorkflowInstanceRepository#updateWorkflowInstance(org.apache.oodt.cas.workflow.structs.WorkflowInstance)
     */
    public synchronized void updateWorkflowInstance(WorkflowInstance wInst)
            throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        PreparedStatement update = null;
        String taskIdField, workflowIdField;

        try {
            conn = dataSource.getConnection();
            conn.setAutoCommit(false);
            statement = conn.createStatement();

            // Bound parameters, so quoteFields no longer applies: adding
            // quotes here would store them.
            taskIdField = wInst.getCurrentTaskId();
            workflowIdField = wInst.getWorkflow().getId();

            String updateStatusSql = "UPDATE workflow_instances SET "
                    + "workflow_instance_status=?, current_task_id=?, "
                    + "workflow_id=?, start_date_time=?, end_date_time=?, "
                    + "current_task_start_date_time=?, "
                    + "current_task_end_date_time=?, priority=?, "
                    + "times_blocked=?"
                    + (hasWaitingOnColumn() ? ", waiting_on=?" : "")
                    + " WHERE workflow_instance_id = ?";

            LOG.log(Level.FINE, "updateStatusSql: Executing: "
                    + updateStatusSql);
            update = conn.prepareStatement(updateStatusSql);
            update.setString(1, wInst.getStatus());
            update.setString(2, taskIdField);
            update.setString(3, workflowIdField);
            update.setString(4, wInst.getStartDateTimeIsoStr());
            update.setString(5, wInst.getEndDateTimeIsoStr());
            update.setString(6, wInst.getCurrentTaskStartDateTimeIsoStr());
            update.setString(7, wInst.getCurrentTaskEndDateTimeIsoStr());
            update.setDouble(8, wInst.getPriority().getValue());
            update.setInt(9, wInst.getTimesBlocked());
            int idParam = 10;
            if (hasWaitingOnColumn()) {
                update.setString(10, wInst.getWaitingOn());
                idParam = 11;
            }
            update.setString(idParam, wInst.getId());
            update.execute();

            // The metadata goes in the same transaction as the row.
            //
            // This used to commit here, then delete the metadata in a
            // transaction of its own, then insert it back one value at a
            // time with a commit for each. An instance with forty keys was
            // forty two transactions, and for the whole of that time a
            // reader saw the instance with some or none of its metadata.
            //
            // Readers do notice. The services layer asks the workflow
            // manager for every instance and filters them in Java, and an
            // instance whose state it cannot resolve is dropped from the
            // list rather than shown. So a running stage blinked out of the
            // Executing page about once every fifteen seconds -- measured at
            // 17:08:36, :55, 17:09:06, :25 on a four hundred and fifty eight
            // instance run -- and it is the page you watch to find out
            // whether the stage is moving.
            //
            // One commit also means one fsync rather than forty two, on a
            // repository the engine writes to constantly.
            removeWorkflowInstanceMetadata(conn, wInst.getId());
            addWorkflowInstanceMetadata(conn, wInst);
            conn.commit();

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception updating workflow instance. Message: "
                            + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback updateWorkflowInstanceStatus "
                                + "transaction. Message: " + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (update != null) {
                try {
                    update.close();
                } catch (SQLException ignore) {
                }
            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.engine.WorkflowInstanceRepository#removeWorkflowInstance(org.apache.oodt.cas.workflow.structs.WorkflowInstance)
     */
    public synchronized void removeWorkflowInstance(WorkflowInstance wInst)
            throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;

        try {
            conn = dataSource.getConnection();
            conn.setAutoCommit(false);
            statement = conn.createStatement();

            String deleteSql = "DELETE FROM workflow_instances "
                    + "WHERE workflow_instance_id = " + wInst.getId();

            LOG.log(Level.FINE, "sql: Executing: " + deleteSql);
            statement.execute(deleteSql);
            conn.commit();

            // now remove its metadata
            removeWorkflowInstanceMetadata(wInst.getId());

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception removing workflow instance. Message: "
                            + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback removeWorkflowInstance "
                                + "transaction. Message: " + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.engine.WorkflowInstanceRepository#getWorkflowInstanceById(java.lang.String)
     */
    public WorkflowInstance getWorkflowInstanceById(String workflowInstId)
            throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        ResultSet rs = null;

        WorkflowInstance workflowInst = null;

        try {
            conn = dataSource.getConnection();
            statement = conn.createStatement();

            String getWorkflowSql = "SELECT * from workflow_instances "
                    + "WHERE workflow_instance_id = " + workflowInstId;

            LOG.log(Level.FINE, "getWorkflowInstanceById: Executing: "
                    + getWorkflowSql);
            rs = statement.executeQuery(getWorkflowSql);

            while (rs.next()) {
                workflowInst = DbStructFactory.getWorkflowInstance(rs);
                // add its metadata
                readWorkflowInstanceMetadata(conn, workflowInst);
            }

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception getting workflow instance. Message: "
                            + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback getWorkflowInstanceById "
                                + "transaction. Message: " + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignore) {
                }

            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

        return workflowInst;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.engine.WorkflowInstanceRepository#getWorkflowInstances()
     */
    public List getWorkflowInstances() throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        ResultSet rs = null;
        List workflowInsts = null;

        try {
            conn = dataSource.getConnection();
            statement = conn.createStatement();

            String getWorkflowSql = "SELECT * from workflow_instances "
                    + "ORDER BY workflow_instance_id DESC";

            LOG.log(Level.FINE, "getWorkflowInstances: Executing: "
                    + getWorkflowSql);
            rs = statement.executeQuery(getWorkflowSql);

            workflowInsts = new Vector();
            while (rs.next()) {
                WorkflowInstance workflowInst = DbStructFactory
                        .getWorkflowInstance(rs);
                // add its metadata
                readWorkflowInstanceMetadata(conn, workflowInst);
                workflowInsts.add(workflowInst);
            }

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception getting workflow instance. Message: "
                            + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback getWorkflowInstances "
                                + "transaction. Message: " + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignore) {
                }

            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

        return workflowInsts;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.engine.WorkflowInstanceRepository#getWorkflowInstancesByStatus(java.lang.String)
     */
    public List getWorkflowInstancesByStatus(String status)
            throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        PreparedStatement select = null;
        ResultSet rs = null;

        List workflowInsts = null;

        try {
            conn = dataSource.getConnection();
            statement = conn.createStatement();

            String getWorkflowSql = "SELECT * from workflow_instances "
                    + "WHERE workflow_instance_status = ? "
                    + "ORDER BY workflow_instance_id DESC";

            LOG.log(Level.FINE, "getWorkflowInstancesByStatus: Executing: "
                    + getWorkflowSql);
            select = conn.prepareStatement(getWorkflowSql);
            select.setString(1, status);
            rs = select.executeQuery();

            workflowInsts = new Vector();
            while (rs.next()) {
                WorkflowInstance workflowInst = DbStructFactory
                        .getWorkflowInstance(rs);
                // add its metadata
                readWorkflowInstanceMetadata(conn, workflowInst);
                workflowInsts.add(workflowInst);
            }

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception getting workflow instance. Message: "
                            + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback getWorkflowInstancesByStatus "
                                + "transaction. Message: " + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignore) {
                }

            }

            if (select != null) {
                try {
                    select.close();
                } catch (SQLException ignore) {
                }
            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

        return workflowInsts;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#getNumWorkflowInstances()
     */
    public int getNumWorkflowInstances() throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        ResultSet rs = null;
        int numInsts = -1;

        try {
            conn = dataSource.getConnection();
            statement = conn.createStatement();

            String getWorkflowSql = "SELECT COUNT(workflow_instance_id) AS num_insts from workflow_instances";

            LOG.log(Level.FINE, "getNumWorkflowInstances: Executing: "
                    + getWorkflowSql);
            rs = statement.executeQuery(getWorkflowSql);

            while (rs.next()) {
                numInsts = rs.getInt("num_insts");
            }

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception getting num workflow instances. Message: "
                            + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback getNumWorkflowInstances "
                                + "transaction. Message: " + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignore) {
                }

            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

        return numInsts;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#getNumWorkflowInstancesByStatus(java.lang.String)
     */
    public int getNumWorkflowInstancesByStatus(String status)
            throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        PreparedStatement metInsert = null;
        PreparedStatement pagedSelect = null;
        PreparedStatement select = null;
        ResultSet rs = null;
        int numInsts = -1;

        try {
            conn = dataSource.getConnection();
            statement = conn.createStatement();

            String getWorkflowSql = "SELECT COUNT(workflow_instance_id) AS num_insts from workflow_instances "
                    + "WHERE workflow_instance_status = ?";

            LOG.log(Level.FINE, "getNumWorkflowInstancesByStatus: Executing: "
                    + getWorkflowSql);
            select = conn.prepareStatement(getWorkflowSql);
            select.setString(1, status);
            rs = select.executeQuery();

            while (rs.next()) {
                numInsts = rs.getInt("num_insts");
            }

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception getting num workflow instances by status. Message: "
                            + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback getNumWorkflowInstancesByStatus "
                                + "transaction. Message: " + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignore) {
                }

            }

            if (select != null) {
                try {
                    select.close();
                } catch (SQLException ignore) {
                }
            }

            if (pagedSelect != null) {
                try {
                    pagedSelect.close();
                } catch (SQLException ignore) {
                }
            }

            if (metInsert != null) {
                try {
                    metInsert.close();
                } catch (SQLException ignore) {
                }
            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

        return numInsts;
    }

    protected List paginateWorkflows(int pageNum, String status)
            throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        PreparedStatement pagedSelect = null;
        ResultSet rs = null;

        List wInstIds = null;
        int numResults;

        if (status == null || (status.equals(""))) {
            numResults = getNumWorkflowInstances();
        } else {
            numResults = getNumWorkflowInstancesByStatus(status);
        }

        try {
            conn = dataSource.getConnection();
            statement = conn.createStatement(ResultSet.TYPE_SCROLL_INSENSITIVE,
                    ResultSet.CONCUR_READ_ONLY);

            String getWorkflowSql = "SELECT workflow_instance_id FROM workflow_instances ";
            boolean filterByStatus = status != null && !status.equals("");
            if (filterByStatus) {
                getWorkflowSql += "WHERE workflow_instance_status = ? ";
            }

            getWorkflowSql += "ORDER BY workflow_instance_id DESC ";

            LOG.log(Level.FINE, "workflow instance paged query: executing: "
                    + getWorkflowSql);

            pagedSelect = conn.prepareStatement(getWorkflowSql,
                    ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY);
            if (filterByStatus) {
                pagedSelect.setString(1, status);
            }
            rs = pagedSelect.executeQuery();
            wInstIds = new Vector();

            int startNum = (pageNum - 1) * pageSize;

            if (startNum > numResults) {
                startNum = 0;
            }

            // This used to call rs.next() to get a "relative cursor", count
            // that row on page 1 and not on later pages, then rs.relative()
            // from wherever it had landed. On page 2 and beyond the cursor
            // ended up ON the page's first row and the loop below then
            // called next() past it, so one instance was skipped at every
            // page boundary: with four instances at a page size of three,
            // the fourth appeared on no page at all and page 2 came back
            // empty while getTotalPages() still counted it.
            //
            // Positioning to the row *before* the page and letting the loop
            // advance onto the first one needs no special case for page 1,
            // where startNum is 0 and the cursor is already before the first
            // row.
            if (startNum > 0) {
                rs.absolute(startNum);
            }

            int numGrabbed = 0;
            while (numGrabbed < pageSize && rs.next()) {
                wInstIds.add(rs.getString("workflow_instance_id"));
                numGrabbed++;
            }

            if (wInstIds.size() == 0) {
                wInstIds = null;
            }

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING, "Exception performing query. Message: "
                    + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback query transaction. Message: "
                                + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignore) {
                }

            }

            if (pagedSelect != null) {
                try {
                    pagedSelect.close();
                } catch (SQLException ignore) {
                }
            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

        return wInstIds;
    }

    /**
     * Reads an instance's metadata over a connection the caller already holds.
     *
     * <p>
     * The caller passes its own connection because every caller of this method
     * is part-way through reading instances and is holding one. Taking a
     * second connection per instance exhausts the pool: with the pool's
     * default of eight, eight readers each holding one and each asking for
     * another wait on each other for good, and a thread holding this
     * repository's monitor while it waits takes every writer down with it.
     * </p>
     */
    private void readWorkflowInstanceMetadata(Connection conn,
            WorkflowInstance inst) throws InstanceRepositoryException {
        Statement statement = null;
        ResultSet rs = null;

        Metadata met = new Metadata();

        try {
            statement = conn.createStatement();

            String getWorkflowSql = "SELECT * from workflow_instance_metadata "
                    + "WHERE workflow_instance_id = " + inst.getId();

            LOG.log(Level.FINE, "Executing: " + getWorkflowSql);
            rs = statement.executeQuery(getWorkflowSql);

            while (rs.next()) {
                String key = rs.getString("workflow_met_key");
                if (PARENT_KEY.equals(key)) {
                    inst.setParentInstanceId(rs.getString("workflow_met_val"));
                    continue;
                }
                met.addMetadata(key, fromStored(rs
                        .getString("workflow_met_val")));
            }

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception getting workflow instance metadata. Message: "
                            + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignore) {
                }

            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }
            // The connection belongs to the caller, so it is not closed here.
        }

        inst.setSharedContext(met);
    }

    /**
     * The metadata value a row holds.
     *
     * <p>
     * Rows written before {@link #toStored} may hold a value either URL-encoded
     * or as it was, and do not say which. One that is not exactly what some
     * value is encoded as was never encoded, so it is the value itself.
     * </p>
     */
    private static String fromStored(String stored) {
        if (stored == null) {
            return null;
        }
        try {
            String decoded = URLDecoder.decode(stored, "UTF-8");
            return URLEncoder.encode(decoded, "UTF-8").equals(stored)
                    ? decoded : stored;
        } catch (IllegalArgumentException notEncoded) {
            return stored;
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * What to store for {@link #fromStored} to give the value back: the value,
     * unless it would be taken for an encoded one. Encoding can triple a
     * value's length, and the column's is limited.
     */
    private static String toStored(String value) {
        if (value.equals(fromStored(value))) {
            return value;
        }
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private synchronized void addWorkflowInstanceMetadata(WorkflowInstance inst)
            throws InstanceRepositoryException {

        if (inst.getSharedContext() != null
                && inst.getSharedContext().getMap().keySet().size() > 0) {
            for (String key : inst.getSharedContext().getMap().keySet()) {
                if (PARENT_KEY.equals(key)) {
                    continue;
                }
                List vals = inst.getSharedContext().getAllMetadata(key);
                if (vals != null && vals.size() > 0) {
                    for (Object val1 : vals) {
                        String val = (String) val1;
                        if (val != null && !val.equals("")) {
                            addMetadataValue(inst.getId(), key, val);
                        }
                    }
                }

            }
        }

    }

    private synchronized void addMetadataValue(String wInstId, String key,
            String val) throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;
        PreparedStatement metInsert = null;

        try {
            conn = dataSource.getConnection();
            conn.setAutoCommit(false);
            statement = conn.createStatement();
            String addMetSql = "INSERT INTO workflow_instance_metadata"
                    + " (workflow_instance_id,workflow_met_key,workflow_met_val)"
                    + " VALUES (?, ?, ?)";

            // The value was URL-encoded and the key beside it was not, which
            // is how a shared-context key carrying an apostrophe broke the
            // statement. Both are bound now.
            LOG.log(Level.FINE, "sql: Executing: " + addMetSql);
            metInsert = conn.prepareStatement(addMetSql);
            metInsert.setString(1, wInstId);
            metInsert.setString(2, key);
            metInsert.setString(3, toStored(val));
            metInsert.execute();

            conn.commit();
        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING, "Exception adding metadata [" + key + "=>"
                    + val + "] to workflow inst: [" + wInstId + "]. Message: "
                    + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback addMetadataValue transaction. Message: "
                                + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {

            if (metInsert != null) {
                try {
                    metInsert.close();
                } catch (SQLException ignore) {
                }
            }

            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }

    }

    /**
     * Delete an instance's metadata inside a transaction the caller owns.
     *
     * <p>
     * No commit: the caller decides when the change becomes visible, which
     * is the whole point of doing this alongside the row update.
     * </p>
     */
    private void removeWorkflowInstanceMetadata(Connection conn,
            String workflowInstId) throws InstanceRepositoryException {
        PreparedStatement delete = null;
        try {
            // All but the parent, which the instance being stored may not
            // know: one that arrived from a client does not.
            String deleteSql = "DELETE FROM workflow_instance_metadata "
                    + "WHERE workflow_instance_id = " + workflowInstId
                    + " AND workflow_met_key <> ?";
            LOG.log(Level.FINE, "sql: Executing: " + deleteSql);
            delete = conn.prepareStatement(deleteSql);
            delete.setString(1, PARENT_KEY);
            delete.execute();
        } catch (Exception e) {
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (delete != null) {
                try {
                    delete.close();
                } catch (SQLException ignore) {
                }
            }
        }
    }

    private void addParent(Connection conn, String workflowInstId,
            String parentInstanceId) throws SQLException {
        try (PreparedStatement insert = conn.prepareStatement("INSERT INTO "
                + "workflow_instance_metadata (workflow_instance_id, "
                + "workflow_met_key, workflow_met_val) VALUES (?, ?, ?)")) {
            insert.setString(1, workflowInstId);
            insert.setString(2, PARENT_KEY);
            insert.setString(3, parentInstanceId);
            insert.execute();
        }
    }

    /**
     * Insert an instance's metadata inside a transaction the caller owns.
     *
     * <p>
     * One statement for the lot, rather than a connection and a commit per
     * value as the standalone version does.
     * </p>
     */
    private void addWorkflowInstanceMetadata(Connection conn,
            WorkflowInstance inst) throws InstanceRepositoryException {
        if (inst.getSharedContext() == null
                || inst.getSharedContext().getMap().keySet().isEmpty()) {
            return;
        }
        PreparedStatement insert = null;
        try {
            insert = conn.prepareStatement("INSERT INTO "
                    + "workflow_instance_metadata "
                    + "(workflow_instance_id, workflow_met_key, "
                    + "workflow_met_val) VALUES (?, ?, ?)");
            for (String key : inst.getSharedContext().getMap().keySet()) {
                if (PARENT_KEY.equals(key)) {
                    continue;
                }
                List vals = inst.getSharedContext().getAllMetadata(key);
                if (vals == null) {
                    continue;
                }
                for (Object each : vals) {
                    String val = (String) each;
                    if (val == null || val.equals("")) {
                        continue;
                    }
                    insert.setString(1, inst.getId());
                    insert.setString(2, key);
                    insert.setString(3, toStored(val));
                    insert.addBatch();
                }
            }
            insert.executeBatch();
        } catch (Exception e) {
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (insert != null) {
                try {
                    insert.close();
                } catch (SQLException ignore) {
                }
            }
        }
    }

    private synchronized void removeWorkflowInstanceMetadata(
            String workflowInstId) throws InstanceRepositoryException {
        Connection conn = null;
        Statement statement = null;

        try {
            conn = dataSource.getConnection();
            conn.setAutoCommit(false);
            statement = conn.createStatement();

            String deleteSql = "DELETE FROM workflow_instance_metadata "
                    + "WHERE workflow_instance_id = " + workflowInstId;

            LOG.log(Level.FINE, "sql: Executing: " + deleteSql);
            statement.execute(deleteSql);
            conn.commit();

        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG.log(Level.WARNING,
                    "Exception removing workflow instance metadata. Message: "
                            + e.getMessage());
            try {
                if (conn != null) {
                    conn.rollback();
                }
            } catch (SQLException e2) {
                LOG.log(Level.SEVERE,
                        "Unable to rollback removeWorkflowInstanceMetadata "
                                + "transaction. Message: " + e2.getMessage());
            }
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignore) {
                }

            }

            if (conn != null) {
                try {
                    conn.close();

                } catch (SQLException ignore) {
                }

            }
        }
    }


    /**
     * Close the database, when it is one this process is running itself.
     *
     * <p>
     * An embedded HSQLDB file database is opened by the first connection and
     * stays open until it is told to shut down. Closing connections is not
     * enough and neither is stopping everything above it: the database keeps
     * a timer thread of its own, which holds the process alive and goes on
     * writing the heartbeat in the lock file. A workflow manager stopped this
     * way left a JVM listening on nothing, holding the instance database for
     * hours, and every later attempt to empty that database was refused with
     * "Database lock acquisition failure" against a lock whose owner had
     * already been asked to stop.
     * </p>
     *
     * <p>
     * Only for a database this process runs. A server somewhere else is not
     * ours to shut down, and the URL is what tells the two apart.
     * </p>
     */
    @Override
    public void release() {
        Connection conn = null;
        Statement statement = null;
        try {
            conn = dataSource.getConnection();
            String url = conn.getMetaData().getURL();
            if (url == null || !url.contains("hsqldb:file:")) {
                return;
            }
            statement = conn.createStatement();
            statement.execute("SHUTDOWN");
            LOG.log(Level.INFO, "Closed the workflow instance database at ["
                + url + "]");
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Unable to close the workflow instance "
                + "database: " + e.getMessage());
        } finally {
            if (statement != null) {
                try {
                    statement.close();
                } catch (SQLException ignored) {
                }
            }
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                }
            }
        }
    }
}
