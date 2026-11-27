package com.rstree.data;

public enum NodeStatus {
    /** Every craft for this pattern has finished; RS has dropped the node. */
    DONE,
    /** Nothing has been crafted or sent yet. */
    TODO,
    /** Some crafts are done, more remain. */
    ACTIVE,
    /** Inputs were handed to the machine and RS is waiting for the outputs to come back. */
    IN_MACHINE,
    /** The crafter is in a lock mode and is waiting before it will accept more. */
    LOCKED,
    /** No machine is connected, or the machine refused the inputs. */
    PROBLEM,
    /** Leaf: taken from storage, already pulled into the task. */
    STORAGE,
    /** Leaf: taken from storage, but RS has not managed to pull all of it yet. */
    WAITING_STORAGE
}
