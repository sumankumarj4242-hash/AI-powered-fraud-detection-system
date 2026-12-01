(async () => {
    const obj = new CourseContent();
    const courseId = obj.getCurrentCourse();
    
    if (typeof dataList === 'undefined' || !dataList) {
        console.error("dataList is not defined. Please reload the page and try again.");
        return;
    }
    
    // Find the current lesson in the course list
    const currentSublessonId = $("#video-activity-tab").data("sublessonId");
    const startIndex = dataList.findIndex(item => item.lessonId === currentSublessonId);
    
    if (startIndex === -1) {
        console.error("Could not find the current active lesson in the course list.");
        return;
    }
    
    console.log(`Starting massive auto-completer for the rest of the course!`);
    console.log(`Starting from lesson index ${startIndex} of ${dataList.length} total items...`);
    
    for (let index = startIndex; index < dataList.length; index++) {
        const item = dataList[index];
        console.log(`-----------------------------------------------`);
        console.log(`Processing Lesson #${index + 1}/${dataList.length}: ${item.topic} (ID: ${item.lessonId}, Type: ${item.type})`);
        
        // We only need to automate video lessons or quizzes
        if (item.type !== 'lesson' && item.type !== 'quiz') {
            console.log(`Skipping type: ${item.type}...`);
            continue;
        }
        
        // 1. Mark video as completed on the server (for lessons)
        if (item.type === 'lesson') {
            const completionInput = {
                type: 'video-activity',
                courseId: courseId,
                sublessonId: item.lessonId,
                level: item.level
            };
            
            console.log(`Registering video completion...`);
            const completionRes = await new Promise((resolve) => {
                authorize.invisibleAjax(completionInput, 'courseContent', resolve);
            });
            console.log("Video completion response:", completionRes);
        }
        
        // 2. Fetch the quiz questions
        const quizInput = { 
            type: "get-quiz", 
            courseId: courseId, 
            sublessonId: item.lessonId 
        };

        console.log("Fetching quiz questions...");
        const quizResponse = await new Promise((resolve) => {
            authorize.ajax(quizInput, "courseContent", resolve);
        });

        let quizData;
        try {
            const resObj = JSON.parse(quizResponse);
            if (resObj && resObj.error) {
                console.warn(`Skipping quiz due to server error: ${resObj.error}`);
                continue;
            }
            quizData = JSON.parse(resObj[item.lessonId]);
        } catch (e) {
            console.warn("No quiz questions found or failed to parse:", e);
            continue;
        }

        const numQuestions = quizData.length;
        if (numQuestions === 0) {
            console.log("No questions for this lesson, moving to next...");
            continue;
        }
        
        // 3. Solve the quiz (Brute force correct answers)
        console.log(`Solving ${numQuestions} quiz questions...`);
        const currentAnswers = {};
        for (let i = 1; i <= numQuestions; i++) {
            currentAnswers[String(i)] = "1";
        }
        
        let solved = false;
        let attempts = 0;
        
        while (!solved && attempts < 10) {
            attempts++;
            const res = await new Promise((resolve) => {
                const input = { 
                    type: "validate-quiz", 
                    courseId: courseId, 
                    sublessonId: item.lessonId, 
                    quizData: currentAnswers 
                };
                authorize.ajax(input, "courseContent", (rawRes) => {
                    resolve(JSON.parse(rawRes));
                });
            });
            
            if (res.validated || res[0]?.validated) {
                solved = true;
                break;
            }
            
            const results = res.result; 
            if (!results) {
                console.error("Server did not return a 'result' array. Skipping.");
                break;
            }
            
            let allCorrect = true;
            for (let i = 0; i < numQuestions; i++) {
                if (results[i] == 0) {
                    allCorrect = false;
                    currentAnswers[String(i + 1)] = String(parseInt(currentAnswers[String(i + 1)]) + 1);
                }
            }
            
            if (allCorrect) {
                solved = true;
                break;
            }
        }
        
        console.log(`Solved answers:`, currentAnswers);
        
        // 4. Submit the correct answers to register completion on the server
        const finalSubmitInput = { 
            type: "validate-quiz", 
            courseId: courseId, 
            sublessonId: item.lessonId, 
            quizData: currentAnswers 
        };
        const submitRes = await new Promise((resolve) => {
            authorize.ajax(finalSubmitInput, "courseContent", resolve);
        });
        console.log("Final quiz submission response:", submitRes);
    }
    
    console.log("Massive Auto-Completer completed successfully!");
    alert("Success! Now reload the page (F5) to see everything unlocked.");
})();