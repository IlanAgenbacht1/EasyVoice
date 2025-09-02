import * as functions from "firebase-functions";
import * as admin from "firebase-admin";

// Initialize the Firebase Admin SDK
admin.initializeApp();
const firestore = admin.firestore();

/**
 * This HTTP-triggered function receives webhook notifications from Trello.
 */
export const trelloWebhookListener = functions.https.onRequest(async (request, response) => {
  // Trello sends a HEAD request to verify the webhook endpoint upon creation.
  // We must respond with a 200 OK.
  if (request.method === "HEAD") {
    response.status(200).send();
    return;
  }

  // Process actual webhook notifications, which are POST requests.
  if (request.method === "POST") {
    const action = request.body.action;
    const boardId = request.body.model.id; // The ID of the board that was updated

    functions.logger.info(`Received Trello webhook for board ${boardId}`, {
      actionType: action.type,
    });

    // Create a simple notification document in Firestore.
    // The app will listen to changes on this document.
    // The document ID will be the Trello Board ID.
    const updateRef = firestore.collection("trello-board-updates").doc(boardId);

    try {
      await updateRef.set({
        lastUpdate: admin.firestore.FieldValue.serverTimestamp(),
        actionType: action.type,
        triggeredBy: action.memberCreator.username,
      });
      functions.logger.log(`Successfully updated Firestore for board ${boardId}`);
      response.status(200).send("Webhook processed successfully.");
    } catch (error) {
      functions.logger.error("Error writing to Firestore", error);
      response.status(500).send("Internal Server Error");
    }
    return;
  }

  // For any other HTTP method, return "Method Not Allowed".
  response.status(405).send("Method Not Allowed");
});
