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

import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LogDocMergePolicy;
import org.apache.lucene.index.LogMergePolicy;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;
import org.apache.oodt.cas.metadata.Metadata;
import org.apache.oodt.cas.workflow.lifecycle.WorkflowLifecycleStage;
import org.apache.oodt.cas.workflow.lifecycle.WorkflowState;
import org.apache.oodt.cas.workflow.structs.Priority;
import org.apache.oodt.cas.workflow.structs.Workflow;
import org.apache.oodt.cas.workflow.structs.WorkflowCondition;
import org.apache.oodt.cas.workflow.structs.WorkflowInstance;
import org.apache.oodt.cas.workflow.structs.WorkflowTask;
import org.apache.oodt.cas.workflow.structs.WorkflowTaskConfiguration;
import org.apache.oodt.cas.workflow.structs.exceptions.InstanceRepositoryException;

import org.safehaus.uuid.UUID;
import org.safehaus.uuid.UUIDGenerator;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Vector;
import java.util.logging.Level;
import java.util.logging.Logger;


/**
 * @author mattmann
 * @version $Revision$
 * 
 * <p>
 * An implementation of the {@link WorkflowEngine} interface that is backed by
 * <a href="http://lucene.apache.org">Apache Lucene</a>.
 * </p>.
 *
 * <h2>Indexes written before Mnemosyne 1.12.0 cannot be read</h2>
 *
 * Lucene reads one major version back, and this moved from Lucene 6 to 10. An
 * instance repository written by Apache OODT will not open. This is usually
 * operational history rather than a record of record, so starting empty is
 * ordinarily fine. See the README.
 */
public class LuceneWorkflowInstanceRepository extends
        AbstractPaginatibleInstanceRepository {
    Directory indexDir = null;
    /* the path to the index directory for this catalog */

    public static final int MERGE_FACTOR = 20;
    /* path to lucene index directory to store wInst info */
    private String idxFilePath = null;

    /* our log stream */
    /**
     * Marks the fields that hold post-conditions rather than pre-conditions.
     * Not characters an id uses, so no task can be named into the clash.
     */
    private static final String POST = "|post";

    private static final Logger LOG = Logger
            .getLogger(LuceneWorkflowInstanceRepository.class.getName());

    /* our workflow inst id generator */
    private static UUIDGenerator generator = UUIDGenerator.getInstance();
    private int mergeFactor = 20;

    /**
     * 
     */
    public LuceneWorkflowInstanceRepository(String idxPath, int pageSize) {
        this.idxFilePath = idxPath;
        this.pageSize = pageSize;
        try {
            indexDir = FSDirectory.open(new File( idxFilePath ).toPath());
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#getNumWorkflowInstances()
     */
    public int getNumWorkflowInstances() throws InstanceRepositoryException {
        IndexSearcher searcher = null;
        int numInsts = -1;
        DirectoryReader reader = null;
        try {
            reader = DirectoryReader.open(indexDir);
        } catch (IOException e) {
            e.printStackTrace();
        }
        try {
            searcher = new IndexSearcher(reader);
            Term instIdTerm = new Term("myfield", "myvalue");
            org.apache.lucene.search.Query query = new TermQuery(instIdTerm);
            Sort sort = new Sort(new SortField("workflow_inst_startdatetime",
                    SortField.Type.STRING, true));
            // count(), because these methods exist to report how many there
            // are. A search sized to one hit stops counting as soon as it
            // can answer, and from Lucene 8 reports a lower bound, so this
            // would have answered 1 however many there were.
            numInsts = searcher.count(query);

        } catch (IOException e) {
            LOG.log(Level.WARNING,
                    "IOException when opening index directory: [" + idxFilePath
                            + "] for search: Message: " + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignore) {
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
        IndexSearcher searcher = null;
        int numInsts = -1;
        DirectoryReader reader = null;
        try {
            reader = DirectoryReader.open(indexDir);
        } catch (IOException e) {
            e.printStackTrace();
        }
        try {
            searcher = new IndexSearcher(reader);
            Term instIdTerm = new Term("workflow_inst_status", status);
            org.apache.lucene.search.Query query = new TermQuery(instIdTerm);
            Sort sort = new Sort(new SortField("workflow_inst_startdatetime",
                    SortField.Type.STRING, true));
            // count(), because these methods exist to report how many there
            // are. A search sized to one hit stops counting as soon as it
            // can answer, and from Lucene 8 reports a lower bound, so this
            // would have answered 1 however many there were.
            numInsts = searcher.count(query);

        } catch (IOException e) {
            LOG.log(Level.WARNING,
                    "IOException when opening index directory: [" + idxFilePath
                            + "] for search: Message: " + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignore) {
                }
            }
        }

        return numInsts;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#addWorkflowInstance(org.apache.oodt.cas.workflow.structs.WorkflowInstance)
     */
    public synchronized void addWorkflowInstance(WorkflowInstance wInst)
            throws InstanceRepositoryException {
        // generate UUID for inst
        UUID uuid = UUIDGenerator.getInstance().generateTimeBasedUUID();
        wInst.setId(uuid.toString());

        writeWorkflowInstanceToCatalog(wInst);

    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#removeWorkflowInstance(org.apache.oodt.cas.workflow.structs.WorkflowInstance)
     */
    public synchronized void removeWorkflowInstance(WorkflowInstance wInst)
            throws InstanceRepositoryException {
        removeWorkflowInstanceDocument(wInst);

    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#updateWorkflowInstance(org.apache.oodt.cas.workflow.structs.WorkflowInstance)
     */
    public synchronized void updateWorkflowInstance(WorkflowInstance wInst)
            throws InstanceRepositoryException {
        // Writing the document would create an id the repository has never
        // seen, so check for it first. The Memory repository logs and
        // returns; the DataSource one updates nothing. A stale status update
        // should not resurrect a workflow nobody is running.
        if (wInst.getId() != null) {
            WorkflowInstance stored = getWorkflowInstanceById(wInst.getId());
            if (stored == null) {
                LOG.log(Level.WARNING, "Attempt to update unknown workflow instance: ["
                        + wInst.getId() + "]: ignoring");
                return;
            }
            // The whole document is replaced, and an instance that arrived
            // from a client does not know its parent.
            wInst.setParentInstanceId(stored.getParentInstanceId());
        }
        writeWorkflowInstanceToCatalog(wInst);
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#getWorkflowInstanceById(java.lang.String)
     */
    public WorkflowInstance getWorkflowInstanceById(String workflowInstId)
            throws InstanceRepositoryException {
        IndexSearcher searcher = null;
        WorkflowInstance wInst = null;
        DirectoryReader reader = null;
        try {
            reader = DirectoryReader.open(indexDir);
        } catch (IOException e) {
            e.printStackTrace();
        }
        try {
            searcher = new IndexSearcher(reader);
            Term instIdTerm = new Term("workflow_inst_id", workflowInstId);
            org.apache.lucene.search.Query query = new TermQuery(instIdTerm);
            // count() rather than reading totalHits off a one-hit search.
            // Until Lucene 8 that count was exact; now a search stops
            // counting once it has enough hits to answer and reports a
            // lower bound, so asking for one hit and trusting the count
            // would fetch one instance where there are hundreds.
            int checkCount = searcher.count(query);

            if (checkCount != 1) {
                LOG.log(Level.WARNING, "The workflow instance: ["
                        + workflowInstId + "] is not being "
                        + "managed by this " + "workflow engine, or "
                        + "is not unique in the catalog: num hits: ["+checkCount+"]");
                return null;
            } else {
                TopDocs topDocs = searcher.search(query, checkCount);
                ScoreDoc[] hits = topDocs.scoreDocs;
                Document instDoc = searcher.storedFields().document(hits[0].doc);
                wInst = toWorkflowInstance(instDoc);
            }

        } catch (IOException e) {
            LOG.log(Level.WARNING,
                    "IOException when opening index directory: [" + idxFilePath
                            + "] for search: Message: " + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignore) {
                }
            }
        }

        return wInst;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#getWorkflowInstances()
     */
    public List getWorkflowInstances() throws InstanceRepositoryException {
        IndexSearcher searcher = null;
        // Empty rather than null, as every other query in this class declares
        // it. An empty index left this null and the null went out over Avro,
        // which cannot write a null array, so the workflow-filtered instances
        // call failed where the unfiltered one returned an empty page.
        List wInsts = new Vector();
        DirectoryReader reader = null;
        try {
            reader = DirectoryReader.open(indexDir);
        } catch (IOException e) {
            e.printStackTrace();
        }
        try {
            searcher = new IndexSearcher(reader);
            Term instIdTerm = new Term("myfield", "myvalue");
            org.apache.lucene.search.Query query = new TermQuery(instIdTerm);
            Sort sort = new Sort(new SortField("workflow_inst_startdatetime",
                    SortField.Type.STRING, true));
            // count() rather than reading totalHits off a one-hit search.
            // Until Lucene 8 that count was exact; now a search stops
            // counting once it has enough hits to answer and reports a
            // lower bound, so asking for one hit and trusting the count
            // would fetch one product where there are hundreds. The
            // compiler is perfectly happy with it either way.
            int checkCount = searcher.count(query);
            if(checkCount > 0) {
                TopDocs topDocs = searcher.search(query, checkCount, sort);
                ScoreDoc[] hits = topDocs.scoreDocs;
                if (checkCount > 0) {
                    wInsts = new Vector(hits.length);

                    for (ScoreDoc hit : hits) {
                        Document doc = searcher.storedFields().document(hit.doc);
                        WorkflowInstance wInst = toWorkflowInstance(doc);
                        wInsts.add(wInst);
                    }
                }
            }

        } catch (IOException e) {
            LOG.log(Level.WARNING,
                    "IOException when opening index directory: [" + idxFilePath
                            + "] for search: Message: " + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignore) {
                }
            }
        }

        return wInsts;
    }
    
    @Override
    public synchronized boolean clearWorkflowInstances() throws InstanceRepositoryException {
      IndexWriter writer = null;
      try {
          IndexWriterConfig config = new IndexWriterConfig(new StandardAnalyzer());
          config.setOpenMode(IndexWriterConfig.OpenMode.CREATE_OR_APPEND);
          LogMergePolicy lmp =new LogDocMergePolicy();
          lmp.setMergeFactor(mergeFactor);
          config.setMergePolicy(lmp);

          writer = new IndexWriter(indexDir, config);
          LOG.log(Level.FINE,
                  "LuceneWorkflowEngine: remove all workflow instances");
          writer.deleteDocuments(new Term("myfield", "myvalue"));
      } catch (IOException e) {
          LOG.log(Level.SEVERE, e.getMessage());
          LOG
                  .log(Level.WARNING,
                          "Exception removing workflow instances from index: Message: "
                                  + e.getMessage());
          throw new InstanceRepositoryException(e.getMessage());
      } finally {
        if (writer != null){
          try{
            writer.close();
          }
          catch(Exception ignore){}
          
          writer = null;
        }

      }
      
      return true;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.WorkflowInstanceRepository#getWorkflowInstancesByStatus(java.lang.String)
     */
    /**
     * Pushes the category filter into the index rather than reading every
     * instance and discarding most of them. The state category is already
     * indexed as workflow_inst_state_category.
     */
    @Override
    public List getWorkflowInstancesByCategory(String category)
            throws InstanceRepositoryException {
        return categorySearch(category, true);
    }

    /**
     * The excluding form cannot be a single term query, so it is expressed as
     * "match everything, then subtract this category" via MUST_NOT.
     */
    @Override
    public List getWorkflowInstancesNotByCategory(String category)
            throws InstanceRepositoryException {
        return categorySearch(category, false);
    }

    private List categorySearch(String category, boolean matching)
            throws InstanceRepositoryException {
        IndexSearcher searcher;
        List wInsts = new Vector();
        DirectoryReader reader = null;
        try {
            reader = DirectoryReader.open(indexDir);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Unable to open index directory: ["
                    + idxFilePath + "]: Message: " + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        }
        try {
            searcher = new IndexSearcher(reader);
            TermQuery categoryQuery = new TermQuery(
                    new Term("workflow_inst_state_category", category));

            org.apache.lucene.search.Query query;
            if (matching) {
                query = categoryQuery;
            } else {
                BooleanQuery.Builder builder = new BooleanQuery.Builder();
                builder.add(new MatchAllDocsQuery(), BooleanClause.Occur.MUST);
                builder.add(categoryQuery, BooleanClause.Occur.MUST_NOT);
                query = builder.build();
            }

            Sort sort = new Sort(new SortField("workflow_inst_startdatetime",
                    SortField.Type.STRING, true));
            // count() rather than reading totalHits off a one-hit search.
            // Until Lucene 8 that count was exact; now a search stops
            // counting once it has enough hits to answer and reports a
            // lower bound, so asking for one hit and trusting the count
            // would fetch one product where there are hundreds. The
            // compiler is perfectly happy with it either way.
            int checkCount = searcher.count(query);
            if (checkCount > 0) {
                TopDocs topDocs = searcher.search(query, checkCount, sort);
                for (ScoreDoc hit : topDocs.scoreDocs) {
                    wInsts.add(toWorkflowInstance(searcher.storedFields().document(hit.doc)));
                }
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "IOException searching index directory: ["
                    + idxFilePath + "]: Message: " + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            try {
                if (reader != null) {
                    reader.close();
                }
            } catch (IOException ignore) {
                LOG.log(Level.FINEST, "Unable to close index reader: Message: "
                        + ignore.getMessage());
            }
        }
        return wInsts;
    }

    public List getWorkflowInstancesByStatus(String status)
            throws InstanceRepositoryException {
        IndexSearcher searcher = null;
        // The interface promises a List, and the Memory and DataSource
        // repositories both return an empty one when nothing matches.
        List wInsts = new Vector();
        DirectoryReader reader = null;
        try {
            reader = DirectoryReader.open(indexDir);
        } catch (IOException e) {
            e.printStackTrace();
        }
        try {
            searcher = new IndexSearcher(reader);
            Term instIdTerm = new Term("workflow_inst_status", status);
            org.apache.lucene.search.Query query = new TermQuery(instIdTerm);
            Sort sort = new Sort(new SortField("workflow_inst_startdatetime",
                    SortField.Type.STRING, true));
            // count() rather than reading totalHits off a one-hit search.
            // Until Lucene 8 that count was exact; now a search stops
            // counting once it has enough hits to answer and reports a
            // lower bound, so asking for one hit and trusting the count
            // would fetch one product where there are hundreds. The
            // compiler is perfectly happy with it either way.
            int checkCount = searcher.count(query);
            if(checkCount > 0) {
                TopDocs topDocs = searcher.search(query, checkCount, sort);
                ScoreDoc[] hits = topDocs.scoreDocs;
                if (hits.length > 0) {
                    for (ScoreDoc hit : hits) {
                        Document doc = searcher.storedFields().document(hit.doc);
                        WorkflowInstance wInst = toWorkflowInstance(doc);
                        wInsts.add(wInst);
                    }
                }
            }

        } catch (IOException e) {
            LOG.log(Level.WARNING,
                    "IOException when opening index directory: [" + idxFilePath
                            + "] for search: Message: " + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignore) {
                }
            }
        }

        return wInsts;
    }

    /*
     * (non-Javadoc)
     * 
     * @see org.apache.oodt.cas.workflow.instrepo.AbstractPaginatibleInstanceRepository#paginateWorkflows(int,
     *      java.lang.String)
     */
    protected List paginateWorkflows(int pageNum, String status)
            throws InstanceRepositoryException {
        List instIds = null;
        IndexSearcher searcher = null;
        DirectoryReader reader = null;
        try {
            reader = DirectoryReader.open(indexDir);
        } catch (IOException e) {
            e.printStackTrace();
        }
        try {
            searcher = new IndexSearcher(reader);

            // construct a Boolean query here
            BooleanQuery.Builder booleanQuery = new BooleanQuery.Builder();

            Term instIdTerm = new Term("myfield", "myvalue");
            if (status != null) {
                Term statusTerm = new Term("workflow_inst_status", status);
                booleanQuery.add(new TermQuery(statusTerm),
                        BooleanClause.Occur.MUST);
            }
            booleanQuery.add(new TermQuery(instIdTerm),
                    BooleanClause.Occur.MUST);

            Sort sort = new Sort(new SortField("workflow_inst_startdatetime",
                    SortField.Type.STRING, true));
            LOG.log(Level.FINE,
                    "Querying LuceneWorkflowInstanceRepository: q: ["
                            + booleanQuery + "]");
            // count() rather than reading totalHits off a one-hit search.
            // Until Lucene 8 that count was exact; now a search stops
            // counting once it has enough hits to answer and reports a
            // lower bound, so asking for one hit and trusting the count
            // would fetch one product where there are hundreds. The
            // compiler is perfectly happy with it either way.
            int checkCount = searcher.count(booleanQuery.build());
            if(checkCount > 0) {
                TopDocs topDocs = searcher.search(booleanQuery.build(), checkCount, sort);
                ScoreDoc[] hits = topDocs.scoreDocs;

                if (hits.length > 0) {

                    int startNum = (pageNum - 1) * pageSize;
                    if (startNum > hits.length) {
                        startNum = 0;
                    }

                    instIds = new Vector(pageSize);

                    for (int i = startNum; i < Math.min(hits.length,
                            (startNum + pageSize)); i++) {
                        Document instDoc = searcher.storedFields().document(hits[i].doc);
                        WorkflowInstance inst = toWorkflowInstance(instDoc);
                        instIds.add(inst.getId());

                    }
                } else {
                    LOG.log(Level.WARNING, "No workflow instances found "
                            + "when attempting to paginate!");
                }
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING,
                    "IOException when opening index directory: [" + idxFilePath
                            + "] for search: Message: " + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (IOException ignore) {
                }
            }
        }

        return instIds;
    }

    private synchronized void removeWorkflowInstanceDocument(
            WorkflowInstance inst) throws InstanceRepositoryException {
        // One reader, opened once. This opened one into a local and a second
        // into the field, and closed whichever the field held, so every call
        // left one behind.
        DirectoryReader reader = null;
        try {
            reader = DirectoryReader.open(indexDir);
        } catch (IOException e) {
            e.printStackTrace();
        }
        try {
            IndexWriterConfig config = new IndexWriterConfig(new StandardAnalyzer());

            config.setOpenMode(IndexWriterConfig.OpenMode.CREATE_OR_APPEND);
            LogMergePolicy lmp =new LogDocMergePolicy();
            lmp.setMergeFactor(mergeFactor);
            config.setMergePolicy(lmp);

            IndexWriter writer = new IndexWriter(indexDir, config);
            LOG.log(Level.FINE,
                    "LuceneWorkflowEngine: remove document from index for workflow instance: ["
                            + inst.getId() + "]");
            writer.deleteDocuments(new Term("workflow_inst_id", inst.getId()));
            writer.close();
        } catch (IOException e) {
            LOG.log(Level.SEVERE, e.getMessage());
            LOG
                    .log(Level.WARNING,
                            "Exception removing workflow instance: ["
                                    + inst.getId() + "] from index: Message: "
                                    + e.getMessage());
            throw new InstanceRepositoryException(e.getMessage());
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Exception ignore) {
                }

            }

        }
    }

    /**
     * Stores the instance, replacing the document it already has, if any. The
     * old document goes and the new one arrives in the same commit, so a
     * reader always finds one or the other.
     */
    private synchronized void writeWorkflowInstanceToCatalog(
            WorkflowInstance wInst) throws InstanceRepositoryException {
        IndexWriter writer = null;

        try {
            IndexWriterConfig config = new IndexWriterConfig(new StandardAnalyzer());

            config.setOpenMode(IndexWriterConfig.OpenMode.CREATE_OR_APPEND);
            LogMergePolicy lmp =new LogDocMergePolicy();
            lmp.setMergeFactor(mergeFactor);
            config.setMergePolicy(lmp);

            writer = new IndexWriter(indexDir, config);
            Document doc = toDoc(wInst);
            writer.updateDocument(new Term("workflow_inst_id", wInst.getId()),
                    doc);
            // Here rather than left to close() below, which only logs, so a
            // caller whose instance was not stored is told.
            writer.commit();
        } catch (IOException e) {
            // With the cause attached. Without it a LockObtainFailedException
            // -- another writer already has this index -- reads as an
            // unexplained indexing failure, and the stack that would have said
            // so was lost.
            LOG.log(Level.WARNING, "Unable to index workflow instance: ["
                    + wInst.getId() + "]: Message: " + e.getMessage(), e);
            throw new InstanceRepositoryException(
                    "Unable to index workflow instance: [" + wInst.getId()
                            + "]: Message: " + e.getMessage(), e);
        } finally {
            // Null when the constructor above threw, which is exactly when
            // this ran: the NullPointerException then replaced the real
            // failure and was printed to stdout, where no log collects it.
            if (writer != null) {
                try {
                    writer.close();
                } catch (Exception e) {
                    LOG.log(Level.WARNING, "Unable to close the index writer "
                            + "for instance [" + wInst.getId() + "]", e);
                }
            }
        }

    }

    private Document toDoc(WorkflowInstance workflowInst) {
        Document doc = new Document();

        // store the workflow instance info first
        doc.add(new Field("workflow_inst_id", workflowInst.getId(),
                StringField.TYPE_STORED));
        
        doc.add(new Field("workflow_inst_timesblocked", 
            String.valueOf(workflowInst.getTimesBlocked()), StringField.TYPE_STORED));
        if (workflowInst.getWaitingOn() != null) {
          doc.add(new Field("workflow_inst_waitingon",
              workflowInst.getWaitingOn(), StringField.TYPE_STORED));
        }
        
        if (workflowInst.getParentInstanceId() != null) {
          doc.add(new Field("workflow_inst_parent_id",
              workflowInst.getParentInstanceId(), StringField.TYPE_STORED));
        }

        // will leave this for back compat, but will also store 
        // category 
        doc.add(new Field("workflow_inst_status", workflowInst.getStatus(),
                StringField.TYPE_STORED));
        
        if(workflowInst.getState() != null){
          WorkflowState state = workflowInst.getState();
        
          if(state.getDescription() != null){
            doc.add(new Field("workflow_inst_state_desc",
                state.getDescription(), StringField.TYPE_STORED));
          }
          
          if(state.getMessage() != null){
            doc.add(new Field("workflow_inst_state_message",
                state.getMessage(), StringField.TYPE_STORED));
          }
          
          if(state.getCategory() != null && state.getCategory().getName() != null){
            doc.add(new Field("workflow_inst_state_category",
                state.getCategory().getName(), StringField.TYPE_STORED));
          }
        }        
        
        doc
                .add(new Field("workflow_inst_current_task_id", workflowInst
                        .getCurrentTaskId(), StringField.TYPE_STORED));

        doc
                .add(new Field(
                        "workflow_inst_currenttask_startdatetime",
                        workflowInst.getCurrentTaskStartDateTimeIsoStr() != null ? workflowInst
                                .getCurrentTaskStartDateTimeIsoStr()
                                : "", StringField.TYPE_STORED));

        doc.add(new SortedDocValuesField("workflow_inst_currenttask_startdatetime", new BytesRef(workflowInst.getCurrentTaskStartDateTimeIsoStr() != null ? workflowInst
                .getCurrentTaskStartDateTimeIsoStr()
                : "")));

        doc.add(new Field("workflow_inst_currenttask_enddatetime", workflowInst
                .getCurrentTaskEndDateTimeIsoStr() != null ? workflowInst
                .getCurrentTaskEndDateTimeIsoStr() : "", StringField.TYPE_STORED));
        doc.add(new SortedDocValuesField("workflow_inst_currenttask_enddatetime", new BytesRef(workflowInst
                .getCurrentTaskEndDateTimeIsoStr() != null ? workflowInst
                .getCurrentTaskEndDateTimeIsoStr() : "")));

        doc.add(new Field("workflow_inst_startdatetime", workflowInst
                .getStartDateTimeIsoStr() != null ? workflowInst
                .getStartDateTimeIsoStr() : "", StringField.TYPE_STORED));
        doc.add(new SortedDocValuesField("workflow_inst_startdatetime", new BytesRef(workflowInst
                .getStartDateTimeIsoStr() != null ? workflowInst
                .getStartDateTimeIsoStr() : "")));

        doc.add(new Field("workflow_inst_enddatetime", workflowInst
                .getEndDateTimeIsoStr() != null ? workflowInst
                .getEndDateTimeIsoStr() : "", StringField.TYPE_STORED));
        doc.add(new SortedDocValuesField("workflow_inst_enddatetime", new BytesRef(workflowInst
                .getEndDateTimeIsoStr() != null ? workflowInst
                .getEndDateTimeIsoStr() : "")));

        doc.add(new Field("workflow_inst_priority",
            workflowInst.getPriority() != null ? 
                String.valueOf(workflowInst.getPriority().getValue()):
                  String.valueOf(Priority.getDefault().getValue()),
                StringField.TYPE_STORED));

        // add all metadata
        addInstanceMetadataToDoc(doc, workflowInst.getSharedContext());

        // store the workflow info too
        doc.add(new Field("workflow_id", workflowInst.getWorkflow().getId(),
                StringField.TYPE_STORED));
        doc.add(new Field("workflow_name",
                workflowInst.getWorkflow().getName(), StringField.TYPE_STORED));

        // store the tasks
        addTasksToDoc(doc, workflowInst.getWorkflow().getTasks());
        
        // store workflow conditions
        Workflow workflow = workflowInst.getWorkflow();
        addConditionsToDoc("workflow_condition_" + workflow.getId(),
            workflow.getPreConditions(), doc);
        addConditionsToDoc("workflow_condition_" + workflow.getId() + POST,
            workflow.getPostConditions(), doc);
        if (workflow.getPreConditionExecutionType() != null) {
          doc.add(new Field("workflow_precondition_execution",
              workflow.getPreConditionExecutionType(),
              StringField.TYPE_STORED));
        }
        if (workflow.getPostConditionExecutionType() != null) {
          doc.add(new Field("workflow_postcondition_execution",
              workflow.getPostConditionExecutionType(),
              StringField.TYPE_STORED));
        }

        // add the default field (so that we can do a query for *)
        doc.add(new Field("myfield", "myvalue", StringField.TYPE_STORED));

        return doc;
    }

    private void addInstanceMetadataToDoc(Document doc, Metadata met) {
        if (met != null && met.getMap().keySet().size() > 0) {
            for (String metKey : met.getMap().keySet()) {
                List metVals = met.getAllMetadata(metKey);
                if (metVals != null && metVals.size() > 0) {
                    for (Object metVal1 : metVals) {
                        String metVal = (String) metVal1;
                        doc.add(new Field(metKey, metVal, StringField.TYPE_STORED));
                    }

                    // now index the field name so that we can use it to
                    // look it up when converting from doc to
                    // WorkflowInstance
                    doc.add(new Field("workflow_inst_met_flds", metKey,
                            StringField.TYPE_STORED));

                }
            }
        }
    }

    private void addTasksToDoc(Document doc, List tasks) {
        if (tasks != null && tasks.size() > 0) {
            for (Object task1 : tasks) {
                WorkflowTask task = (WorkflowTask) task1;
                doc.add(new Field("task_id", task.getTaskId(), StringField.TYPE_STORED));
                doc.add(new Field("task_name", task.getTaskName(),
                        StringField.TYPE_STORED));
                doc.add(new Field("task_order",
                    String.valueOf(task.getOrder()), StringField.TYPE_STORED));
                doc.add(new Field("task_class",
                    task.getTaskInstanceClassName(), StringField.TYPE_STORED));

                addConditionsToDoc(task.getTaskId(), task.getPreConditions(), doc);
                addConditionsToDoc(task.getTaskId() + POST,
                        task.getPostConditions(), doc);
                addRequiredMetFieldsToDoc(task, doc);
                addTaskConfigToDoc(task.getTaskId(), task.getTaskConfig(), doc);
            }
        }
    }

    private void addRequiredMetFieldsToDoc(WorkflowTask task, Document doc) {
        if (task.getRequiredMetFields() != null) {
            for (Object field : task.getRequiredMetFields()) {
                doc.add(new Field(task.getTaskId() + "_required_met_field",
                        (String) field, StringField.TYPE_STORED));
            }
        }
    }

    private void addTaskConfigToDoc(String taskId,
            WorkflowTaskConfiguration config, Document doc) {
        if (config != null) {
            for (Object o : config.getProperties().keySet()) {
                String propName = (String) o;
                String propValue = config.getProperty(propName);

                doc.add(new Field(taskId + "_config_property_name", propName,
                        StringField.TYPE_STORED));
                doc.add(new Field(taskId + "_config_property_value", propValue,
                        StringField.TYPE_STORED));
            }
        }
    }

  private void addConditionsToDoc(String taskId, List conditionList,
      Document doc) {
    if (conditionList != null && conditionList.size() > 0) {
        for (int i = 0; i < conditionList.size(); i++) {
            WorkflowCondition cond = (WorkflowCondition) conditionList.get(i);
            doc.add(new Field(taskId + "_condition_name", cond.getConditionName(),
                    StringField.TYPE_STORED));
            doc.add(new Field(taskId + "_condition_id", cond.getConditionId(),
                    StringField.TYPE_STORED));
            doc.add(new Field(taskId + "_condition_class", cond
                .getConditionInstanceClassName(),StringField.TYPE_STORED));
            doc.add(new Field(taskId + "_condition_order", String.valueOf(cond
                .getOrder()), StringField.TYPE_STORED));
            doc.add(new Field(taskId + "_condition_timeout", String.valueOf(cond
                .getTimeoutSeconds()), StringField.TYPE_STORED));
            doc.add(new Field(taskId + "_condition_optional", String.valueOf(cond.isOptional()),
                    StringField.TYPE_STORED));
            if (cond.getCondConfig() != null) {
                // Numbered, so each condition gets its own properties back.
                String config = taskId + "_condition_" + i + "_config_property_";
                for (String name : cond.getCondConfig().getProperties()
                        .stringPropertyNames()) {
                    doc.add(new Field(config + "name", name,
                            StringField.TYPE_STORED));
                    doc.add(new Field(config + "value", cond.getCondConfig()
                            .getProperty(name), StringField.TYPE_STORED));
                }
            }
        }
    }
  }

    private WorkflowInstance toWorkflowInstance(Document doc) {
        WorkflowInstance inst = new WorkflowInstance();

        // first read all the instance info
        inst.setId(doc.get("workflow_inst_id"));
        
        inst.setWaitingOn(doc.get("workflow_inst_waitingon"));
        inst.setParentInstanceId(doc.get("workflow_inst_parent_id"));
        inst.setTimesBlocked(Integer.parseInt(doc.get("workflow_inst_timesblocked") != 
          null ? doc.get("workflow_inst_timesblocked"):"0"));
        
        // try and construct a state
        WorkflowState state = new WorkflowState();
        state.setName(doc.get("workflow_inst_status"));
        if(doc.get("workflow_inst_state_category") != null){
          WorkflowLifecycleStage category = new WorkflowLifecycleStage();
          category.setName(doc.get("workflow_inst_state_category"));
          state.setCategory(category);
        }
        
        if(doc.get("workflow_inst_state_desc") != null){
          state.setDescription(doc.get("workflow_inst_state_desc"));
        }
        
        if(doc.get("workflow_inst_state_message") != null){
          state.setMessage(doc.get("workflow_inst_state_message"));
        }        
        inst.setState(state);
        inst.setCurrentTaskId(doc.get("workflow_inst_current_task_id"));
        // The two setters below route the value to the task named by
        // currentTaskId and do nothing when no such task is present. The
        // workflow was not built until the end of this method, so the instance
        // held an empty one here and both values were dropped: the write
        // reported success and the read came back empty.
        Workflow workflow = new Workflow();
        workflow.setId(doc.get("workflow_id"));
        workflow.setName(doc.get("workflow_name"));
        workflow.setTasks(toTasks(doc));
        workflow.setPreConditions(toConditions("workflow_condition_"
                + workflow.getId(), doc));
        workflow.setPostConditions(toConditions("workflow_condition_"
                + workflow.getId() + POST, doc));
        workflow.setPreConditionExecutionType(doc
                .get("workflow_precondition_execution"));
        workflow.setPostConditionExecutionType(doc
                .get("workflow_postcondition_execution"));
        inst.setWorkflow(workflow);

        inst.setCurrentTaskStartDateTimeIsoStr(doc
                .get("workflow_inst_currenttask_startdatetime"));
        inst.setCurrentTaskEndDateTimeIsoStr(doc
                .get("workflow_inst_currenttask_enddatetime"));
        inst.setStartDateTimeIsoStr(doc.get("workflow_inst_startdatetime"));
        inst.setEndDateTimeIsoStr(doc.get("workflow_inst_enddatetime"));
        inst.setPriority(Priority.getPriority(doc.get("workflow_inst_priority") != null ? 
            Double.valueOf(doc.get("workflow_inst_priority")):Priority.getDefault().getValue()));

        // read the workflow instance metadata
        Metadata sharedContext = new Metadata();
        String[] instMetFields = doc.getValues("workflow_inst_met_flds");
        if (instMetFields != null && instMetFields.length > 0) {
            for (String fldName : instMetFields) {
                String[] vals = doc.getValues(fldName);
                if (vals != null && vals.length > 0) {
                    for (String val : vals) {
                        sharedContext.addMetadata(fldName, val);
                    }
                }
            }
        }

        inst.setSharedContext(sharedContext);

        return inst;
    }

    private List toTasks(Document doc) {
        List taskList = new Vector();

        String[] taskIds = doc.getValues("task_id");
        String[] taskNames = doc.getValues("task_name");
        String[] taskOrders = doc.getValues("task_order");
        String[] taskClasses = doc.getValues("task_class");

        if (taskIds.length != taskNames.length
                || taskIds.length != taskOrders.length
                || taskIds.length != taskClasses.length) {
            LOG.log(Level.WARNING,
                    "task arrays are not of same size when rebuilding "
                            + "task list from Document!");
            return null;
        }

        for (int i = 0; i < taskIds.length; i++) {
            WorkflowTask task = new WorkflowTask();
            task.setOrder(Integer.parseInt(taskOrders[i]));
            task.setTaskName(taskNames[i]);
            task.setTaskId(taskIds[i]);
            task.setTaskInstanceClassName(taskClasses[i]);

            // An index written before the two were told apart has them all
            // under the first, so that is where they come back.
            task.setPreConditions(toConditions(task.getTaskId(), doc));
            task.setPostConditions(toConditions(task.getTaskId() + POST, doc));
            task.setRequiredMetFields(new Vector<String>(java.util.Arrays
                    .asList(doc.getValues(task.getTaskId()
                            + "_required_met_field"))));
            task.setTaskConfig(toTaskConfig(task.getTaskId(), doc));
            taskList.add(task);
        }

        return taskList;
    }

    private WorkflowTaskConfiguration toTaskConfig(String taskId, Document doc) {
        WorkflowTaskConfiguration taskConfig = new WorkflowTaskConfiguration();

        String[] propNames = doc.getValues(taskId + "_config_property_name");
        String[] propValues = doc.getValues(taskId + "_config_property_value");

        if (propNames == null) {
            return taskConfig;
        }

        if (propNames.length != propValues.length) {
            LOG.log(Level.WARNING,
                    "Task Config prop name and value arrays are not "
                            + "of same size!");
            return null;
        }

        for (int i = 0; i < propNames.length; i++) {
            taskConfig.addConfigProperty(propNames[i], propValues[i]);
        }

        return taskConfig;
    }

    private List toConditions(String taskId, Document doc) {
        List condList = new Vector();

        String[] condNames = doc.getValues(taskId + "_condition_name");
        String[] condClasses = doc.getValues(taskId + "_condition_class");
        String[] condOrders = doc.getValues(taskId + "_condition_order");
        String[] condIds = doc.getValues(taskId + "_condition_id");
        String[] condTimeouts = doc.getValues(taskId+"_condition_timeout");
        String[] condOptionals = doc.getValues(taskId+"_condition_optional");

        if (condNames == null) {
            return condList;
        }
        
        if (condNames.length != condClasses.length
                || condNames.length != condOrders.length
                || condNames.length != condIds.length 
                || (condTimeouts != null && condNames.length != condTimeouts.length)
                || (condOptionals != null && condNames.length != condOptionals.length)) {
            LOG.log(Level.WARNING,
                    "Condition arrays are not of same size when "
                            + "rebuilding from given Document");
            return null;
        }
        
        for (int i = 0; i < condNames.length; i++) {
            WorkflowCondition cond = new WorkflowCondition();
            cond.setConditionId(condIds[i]);
            cond.setConditionInstanceClassName(condClasses[i]);
            cond.setConditionName(condNames[i]);
            cond.setOrder(Integer.parseInt(condOrders[i]));
            if(condTimeouts != null){
              cond.setTimeoutSeconds(Long.parseLong(condTimeouts[i]));
            }
            if(condOptionals != null){
              cond.setOptional(Boolean.valueOf(condOptionals[i]));
            }
            String config = taskId + "_condition_" + i + "_config_property_";
            String[] propNames = doc.getValues(config + "name");
            String[] propValues = doc.getValues(config + "value");
            for (int j = 0; j < propNames.length && j < propValues.length; j++) {
                cond.getCondConfig().addConfigProperty(propNames[j], propValues[j]);
            }
            condList.add(cond);
        }
        
        return condList;
    }


    /**
     * Close the index directory.
     *
     * <p>
     * The directory is opened once, in the constructor, and held for the life
     * of this repository: an FSDirectory is a handle on the index, and until
     * it is closed the process is still using that directory as far as the
     * operating system is concerned.
     * </p>
     *
     * <p>
     * Same reason as the database repository's: whatever a repository keeps
     * open, it keeps for as long as the process lives unless something says
     * otherwise, and the manager's shutdown is the moment to say it.
     * </p>
     */
    @Override
    public void release() {
        // Only the directory. Readers belong to the call that opened them and
        // are closed before it returns, so there is never one outstanding for
        // this to find.
        if (indexDir != null) {
            try {
                indexDir.close();
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Unable to close the index directory ["
                    + idxFilePath + "]: " + e.getMessage());
            }
            indexDir = null;
        }
    }
}
